//! VT100/ANSI terminal grid with scrollback for `LocalTerminalManager.kt` (Phase 7).
//!
//! `vte` (the parser Alacritty uses) turns the byte stream into print/control/CSI/OSC events; [`TermGrid`]
//! implements those as a bounded cell grid:
//! - at most [`MAX_COLS`] x [`MAX_ROWS`] cells on screen;
//! - a scrollback ring bounded by both [`MAX_SCROLLBACK_LINES`] and [`MAX_SCROLLBACK_CELLS`], so a command that
//!   dumps a million lines cannot grow memory without limit;
//! - an alternate screen (DECSET 1049) that keeps one saved copy of the main screen at most.
//!
//! Colors and attributes are kept per cell (SGR 16/256/truecolor, bold, underline, ...). Snapshots go to
//! Kotlin as one versioned little-endian buffer ([`encode_snapshot`] / [`TermGrid::snapshot`]).

use std::collections::VecDeque;

use vte::{Params, Perform};

/// Largest accepted column count.
pub const MAX_COLS: usize = 512;
/// Largest accepted row count.
pub const MAX_ROWS: usize = 256;
/// Largest scrollback line count.
pub const MAX_SCROLLBACK_LINES: usize = 20_000;
/// Largest total scrollback cells (bounds memory independently of the line count).
pub const MAX_SCROLLBACK_CELLS: usize = 2_000_000;

/// Magic and version of the snapshot wire format: "KMT" + version 1.
pub const SNAPSHOT_MAGIC: u32 = 0x4B4D_5401;

/// Default color.
pub const COLOR_DEFAULT: u32 = 0;
/// Tag of an indexed (16/256) color: the low byte is the palette index.
pub const COLOR_INDEXED_TAG: u32 = 0x0100_0000;
/// Tag of a truecolor value: `0x0200_0000 | r << 16 | g << 8 | b`.
pub const COLOR_RGB_TAG: u32 = 0x0200_0000;

// Cell attribute bits.
pub const ATTR_BOLD: u8 = 1;
pub const ATTR_DIM: u8 = 2;
pub const ATTR_ITALIC: u8 = 4;
pub const ATTR_UNDERLINE: u8 = 8;
pub const ATTR_BLINK: u8 = 16;
pub const ATTR_INVERSE: u8 = 32;
pub const ATTR_HIDDEN: u8 = 64;
pub const ATTR_STRIKE: u8 = 128;

/// One screen cell.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Cell {
    pub ch: char,
    pub fg: u32,
    pub bg: u32,
    pub attrs: u8,
}

impl Default for Cell {
    fn default() -> Self {
        Self { ch: ' ', fg: COLOR_DEFAULT, bg: COLOR_DEFAULT, attrs: 0 }
    }
}

/// The current drawing style (SGR state).
#[derive(Clone, Copy, Debug, Default)]
struct Pen {
    fg: u32,
    bg: u32,
    attrs: u8,
}

/// A bounded terminal screen plus its scrollback.
pub struct TermGrid {
    cols: usize,
    rows: usize,
    cells: Vec<Cell>,
    cursor_x: usize,
    cursor_y: usize,
    pen: Pen,
    saved: (usize, usize, Pen),
    scroll_top: usize,
    scroll_bottom: usize,
    cursor_visible: bool,
    /// Pending wrap: the last column was written, the next character starts a new line.
    wrapped: bool,
    scrollback: VecDeque<Vec<Cell>>,
    scrollback_cells: usize,
    max_scrollback: usize,
    parser: vte::Parser,
    in_alt: bool,
    alt_saved: Option<SavedScreen>,
}

/// The main screen parked while the alternate screen is shown.
struct SavedScreen {
    cells: Vec<Cell>,
    cols: usize,
    rows: usize,
    cursor_x: usize,
    cursor_y: usize,
    pen: Pen,
}

impl TermGrid {
    /// A `cols x rows` grid with at most `scrollback` lines of history. Dimensions are clamped to the caps;
    /// zero rows or columns is rejected.
    pub fn new(cols: usize, rows: usize, scrollback: usize) -> Option<Self> {
        if cols == 0 || rows == 0 {
            return None;
        }
        let cols = cols.min(MAX_COLS);
        let rows = rows.min(MAX_ROWS);
        Some(Self {
            cols,
            rows,
            cells: vec![Cell::default(); cols * rows],
            cursor_x: 0,
            cursor_y: 0,
            pen: Pen::default(),
            saved: (0, 0, Pen::default()),
            scroll_top: 0,
            scroll_bottom: rows,
            cursor_visible: true,
            wrapped: false,
            scrollback: VecDeque::new(),
            scrollback_cells: 0,
            max_scrollback: scrollback.min(MAX_SCROLLBACK_LINES),
            parser: vte::Parser::new(),
            in_alt: false,
            alt_saved: None,
        })
    }

    pub fn size(&self) -> (usize, usize) {
        (self.cols, self.rows)
    }

    pub fn cursor(&self) -> (usize, usize) {
        (self.cursor_x, self.cursor_y)
    }

    pub fn cell(&self, x: usize, y: usize) -> Option<Cell> {
        if x >= self.cols || y >= self.rows {
            return None;
        }
        Some(self.cells[y * self.cols + x])
    }

    pub fn scrollback_len(&self) -> usize {
        self.scrollback.len()
    }

    pub fn scrollback_line(&self, index: usize) -> Option<&[Cell]> {
        self.scrollback.get(index).map(Vec::as_slice)
    }

    pub fn cursor_visible(&self) -> bool {
        self.cursor_visible
    }

    pub fn in_alt_screen(&self) -> bool {
        self.in_alt
    }

    /// Feeds terminal bytes. The `vte` parser keeps its state across calls, so an escape sequence split between
    /// two chunks still works.
    pub fn feed(&mut self, bytes: &[u8]) {
        // The parser is a field of self, so it is moved out for the borrow of self as the performer.
        let mut parser = std::mem::take(&mut self.parser);
        for byte in bytes {
            parser.advance(self, *byte);
        }
        self.parser = parser;
    }

    /// Resizes the screen, keeping the top-left content, clamping the cursor, and resetting the scroll region.
    /// While in the alternate screen the saved main screen is resized too, so leaving it restores the main
    /// screen at the new size instead of losing it.
    pub fn resize(&mut self, cols: usize, rows: usize) {
        let cols = cols.clamp(1, MAX_COLS);
        let rows = rows.clamp(1, MAX_ROWS);
        if cols == self.cols && rows == self.rows {
            return;
        }
        let mut cells = vec![Cell::default(); cols * rows];
        let copy_cols = cols.min(self.cols);
        let copy_rows = rows.min(self.rows);
        for y in 0..copy_rows {
            for x in 0..copy_cols {
                cells[y * cols + x] = self.cells[y * self.cols + x];
            }
        }
        self.cells = cells;
        self.cols = cols;
        self.rows = rows;
        self.cursor_x = self.cursor_x.min(cols - 1);
        self.cursor_y = self.cursor_y.min(rows - 1);
        self.scroll_top = 0;
        self.scroll_bottom = rows;
        self.wrapped = false;
        if let Some(saved) = self.alt_saved.as_mut() {
            let mut saved_cells = vec![Cell::default(); cols * rows];
            let copy_cols = cols.min(saved.cols);
            let copy_rows = rows.min(saved.rows);
            for y in 0..copy_rows {
                for x in 0..copy_cols {
                    saved_cells[y * cols + x] = saved.cells[y * saved.cols + x];
                }
            }
            saved.cells = saved_cells;
            saved.cols = cols;
            saved.rows = rows;
            saved.cursor_x = saved.cursor_x.min(cols - 1);
            saved.cursor_y = saved.cursor_y.min(rows - 1);
        }
    }

    /// Encodes the screen, cursor and scrollback for Kotlin.
    pub fn snapshot(&self) -> Vec<u8> {
        encode_snapshot(self)
    }

    // -- internals -------------------------------------------------------------------------------------------

    fn push_scrollback(&mut self, line: Vec<Cell>) {
        if self.max_scrollback == 0 {
            return;
        }
        self.scrollback_cells += line.len();
        self.scrollback.push_back(line);
        while self.scrollback.len() > self.max_scrollback || self.scrollback_cells > MAX_SCROLLBACK_CELLS {
            match self.scrollback.pop_front() {
                Some(old) => self.scrollback_cells -= old.len(),
                None => break,
            }
        }
    }

    fn linefeed(&mut self) {
        if self.cursor_y == self.scroll_bottom - 1 {
            self.scroll_up_region(self.scroll_top, self.scroll_bottom, 1, true);
        } else if self.cursor_y + 1 < self.rows {
            self.cursor_y += 1;
        }
        self.wrapped = false;
    }

    fn reverse_index(&mut self) {
        if self.cursor_y == self.scroll_top {
            self.scroll_down_region(self.scroll_top, self.scroll_bottom, 1);
        } else if self.cursor_y > 0 {
            self.cursor_y -= 1;
        }
    }

    fn scroll_up_region(&mut self, top: usize, bottom: usize, count: usize, save: bool) {
        let count = count.min(bottom - top);
        for _ in 0..count {
            let line = self.cells[top * self.cols..(top + 1) * self.cols].to_vec();
            if save && top == 0 && !self.in_alt {
                self.push_scrollback(line);
            }
            self.cells.copy_within((top + 1) * self.cols..bottom * self.cols, top * self.cols);
            for cell in &mut self.cells[(bottom - 1) * self.cols..bottom * self.cols] {
                *cell = Cell::default();
            }
        }
    }

    fn scroll_down_region(&mut self, top: usize, bottom: usize, count: usize) {
        let count = count.min(bottom - top);
        for _ in 0..count {
            self.cells.copy_within(top * self.cols..(bottom - 1) * self.cols, (top + 1) * self.cols);
            for cell in &mut self.cells[top * self.cols..(top + 1) * self.cols] {
                *cell = Cell::default();
            }
        }
    }

    fn put_char(&mut self, ch: char) {
        if self.wrapped {
            self.linefeed();
            self.cursor_x = 0;
            self.wrapped = false;
        }
        let index = self.cursor_y * self.cols + self.cursor_x;
        self.cells[index] = Cell { ch, fg: self.pen.fg, bg: self.pen.bg, attrs: self.pen.attrs };
        if self.cursor_x + 1 >= self.cols {
            self.wrapped = true;
        } else {
            self.cursor_x += 1;
        }
    }

    fn erase_cell(&mut self, x: usize, y: usize) {
        if x < self.cols && y < self.rows {
            let index = y * self.cols + x;
            // erased cells take the current background, like a real terminal
            self.cells[index] = Cell { ch: ' ', fg: COLOR_DEFAULT, bg: self.pen.bg, attrs: 0 };
        }
    }

    fn erase_line(&mut self, mode: u16) {
        let y = self.cursor_y;
        match mode {
            0 => {
                for x in self.cursor_x..self.cols {
                    self.erase_cell(x, y);
                }
            }
            1 => {
                for x in 0..=self.cursor_x.min(self.cols - 1) {
                    self.erase_cell(x, y);
                }
            }
            2 => {
                for x in 0..self.cols {
                    self.erase_cell(x, y);
                }
            }
            _ => {}
        }
    }

    fn erase_display(&mut self, mode: u16) {
        match mode {
            0 => {
                self.erase_line(0);
                for y in self.cursor_y + 1..self.rows {
                    for x in 0..self.cols {
                        self.erase_cell(x, y);
                    }
                }
            }
            1 => {
                self.erase_line(1);
                for y in 0..self.cursor_y {
                    for x in 0..self.cols {
                        self.erase_cell(x, y);
                    }
                }
            }
            2 | 3 => {
                for y in 0..self.rows {
                    for x in 0..self.cols {
                        self.erase_cell(x, y);
                    }
                }
                if mode == 3 {
                    self.scrollback.clear();
                    self.scrollback_cells = 0;
                }
            }
            _ => {}
        }
    }

    fn enter_alt(&mut self) {
        if self.in_alt {
            return;
        }
        let saved_cells = std::mem::take(&mut self.cells);
        self.alt_saved = Some(SavedScreen {
            cells: saved_cells,
            cols: self.cols,
            rows: self.rows,
            cursor_x: self.cursor_x,
            cursor_y: self.cursor_y,
            pen: self.pen,
        });
        self.cells = vec![Cell::default(); self.cols * self.rows];
        self.cursor_x = 0;
        self.cursor_y = 0;
        self.wrapped = false;
        self.in_alt = true;
    }

    fn leave_alt(&mut self) {
        if !self.in_alt {
            return;
        }
        if let Some(saved) = self.alt_saved.take() {
            let mut cells = vec![Cell::default(); self.cols * self.rows];
            // the saved screen can be a different size after a resize: copy what overlaps
            for row in 0..self.rows.min(saved.rows) {
                for col in 0..self.cols.min(saved.cols) {
                    cells[row * self.cols + col] = saved.cells[row * saved.cols + col];
                }
            }
            self.cells = cells;
            self.cursor_x = saved.cursor_x.min(self.cols - 1);
            self.cursor_y = saved.cursor_y.min(self.rows - 1);
            self.pen = saved.pen;
        }
        self.in_alt = false;
    }

    fn set_pen_sgr(&mut self, values: &[u16]) {
        let mut i = 0;
        while i < values.len() {
            match values[i] {
                0 => self.pen = Pen::default(),
                1 => self.pen.attrs |= ATTR_BOLD,
                2 => self.pen.attrs |= ATTR_DIM,
                3 => self.pen.attrs |= ATTR_ITALIC,
                4 => self.pen.attrs |= ATTR_UNDERLINE,
                5 | 6 => self.pen.attrs |= ATTR_BLINK,
                7 => self.pen.attrs |= ATTR_INVERSE,
                8 => self.pen.attrs |= ATTR_HIDDEN,
                9 => self.pen.attrs |= ATTR_STRIKE,
                21 | 22 => self.pen.attrs &= !(ATTR_BOLD | ATTR_DIM),
                23 => self.pen.attrs &= !ATTR_ITALIC,
                24 => self.pen.attrs &= !ATTR_UNDERLINE,
                25 => self.pen.attrs &= !ATTR_BLINK,
                27 => self.pen.attrs &= !ATTR_INVERSE,
                28 => self.pen.attrs &= !ATTR_HIDDEN,
                29 => self.pen.attrs &= !ATTR_STRIKE,
                30..=37 => self.pen.fg = COLOR_INDEXED_TAG | u32::from(values[i] - 30),
                39 => self.pen.fg = COLOR_DEFAULT,
                40..=47 => self.pen.bg = COLOR_INDEXED_TAG | u32::from(values[i] - 40),
                49 => self.pen.bg = COLOR_DEFAULT,
                90..=97 => self.pen.fg = COLOR_INDEXED_TAG | u32::from(values[i] - 90 + 8),
                100..=107 => self.pen.bg = COLOR_INDEXED_TAG | u32::from(values[i] - 100 + 8),
                38 | 48 => {
                    let target = if values[i] == 38 { 0 } else { 1 };
                    let color = match values.get(i + 1).copied() {
                        Some(5) => values.get(i + 2).map(|index| COLOR_INDEXED_TAG | u32::from(*index & 0xFF)),
                        Some(2) => match (values.get(i + 2), values.get(i + 3), values.get(i + 4)) {
                            (Some(r), Some(g), Some(b)) => Some(
                                COLOR_RGB_TAG
                                    | (u32::from(*r & 0xFF) << 16)
                                    | (u32::from(*g & 0xFF) << 8)
                                    | u32::from(*b & 0xFF),
                            ),
                            _ => None,
                        },
                        _ => None,
                    };
                    if let Some(color) = color {
                        if target == 0 {
                            self.pen.fg = color;
                        } else {
                            self.pen.bg = color;
                        }
                    }
                    // skip the extended parameters (5;n or 2;r;g;b)
                    i += match values.get(i + 1) {
                        Some(5) => 2,
                        Some(2) => 4,
                        _ => 0,
                    };
                }
                _ => {}
            }
            i += 1;
        }
    }
}

/// First raw parameter value, `0` included (`None` when absent).
fn raw_param(params: &Params, index: usize) -> Option<u16> {
    params.iter().nth(index).and_then(|values| values.first().copied())
}

/// Parameter with terminal defaults: absent or 0 becomes `default`.
fn param(params: &Params, index: usize, default: u16) -> u16 {
    match raw_param(params, index) {
        Some(0) | None => default,
        Some(value) => value,
    }
}

impl Perform for TermGrid {
    fn print(&mut self, c: char) {
        self.put_char(c);
    }

    fn execute(&mut self, byte: u8) {
        match byte {
            0x08 => {
                self.cursor_x = self.cursor_x.saturating_sub(1);
                self.wrapped = false;
            }
            0x09 => {
                let next = (self.cursor_x / 8 + 1) * 8;
                self.cursor_x = next.min(self.cols - 1);
            }
            0x0A | 0x0B | 0x0C => self.linefeed(),
            0x0D => {
                self.cursor_x = 0;
                self.wrapped = false;
            }
            _ => {}
        }
    }

    fn csi_dispatch(&mut self, params: &Params, intermediates: &[u8], _ignore: bool, action: char) {
        let private = intermediates.contains(&b'?');
        // any CSI but SGR ends a pending wrap
        if action != 'm' {
            self.wrapped = false;
        }
        match action {
            'A' => self.cursor_y = self.cursor_y.saturating_sub(param(params, 0, 1) as usize),
            'B' => self.cursor_y = (self.cursor_y + param(params, 0, 1) as usize).min(self.rows - 1),
            'C' => self.cursor_x = (self.cursor_x + param(params, 0, 1) as usize).min(self.cols - 1),
            'D' => self.cursor_x = self.cursor_x.saturating_sub(param(params, 0, 1) as usize),
            'E' => {
                self.cursor_y = (self.cursor_y + param(params, 0, 1) as usize).min(self.rows - 1);
                self.cursor_x = 0;
            }
            'F' => {
                self.cursor_y = self.cursor_y.saturating_sub(param(params, 0, 1) as usize);
                self.cursor_x = 0;
            }
            'G' => self.cursor_x = (param(params, 0, 1) as usize - 1).min(self.cols - 1),
            'd' => self.cursor_y = (param(params, 0, 1) as usize - 1).min(self.rows - 1),
            'H' | 'f' => {
                self.cursor_y = (param(params, 0, 1) as usize - 1).min(self.rows - 1);
                self.cursor_x = (param(params, 1, 1) as usize - 1).min(self.cols - 1);
            }
            'J' => self.erase_display(raw_param(params, 0).unwrap_or(0)),
            'K' => self.erase_line(raw_param(params, 0).unwrap_or(0)),
            'm' => {
                let values: Vec<u16> = params.iter().flatten().copied().collect();
                self.set_pen_sgr(&values);
            }
            'L' => {
                let count = param(params, 0, 1) as usize;
                let top = self.cursor_y.max(self.scroll_top);
                if top < self.scroll_bottom {
                    self.scroll_down_region(top, self.scroll_bottom, count);
                }
            }
            'M' => {
                let count = param(params, 0, 1) as usize;
                let top = self.cursor_y.max(self.scroll_top);
                if top < self.scroll_bottom {
                    self.scroll_up_region(top, self.scroll_bottom, count, false);
                }
            }
            'P' => {
                let count = (param(params, 0, 1) as usize).min(self.cols - self.cursor_x);
                let y = self.cursor_y;
                for x in self.cursor_x..self.cols {
                    let source = x + count;
                    self.cells[y * self.cols + x] =
                        if source < self.cols { self.cells[y * self.cols + source] } else { Cell::default() };
                }
            }
            '@' => {
                let count = (param(params, 0, 1) as usize).min(self.cols - self.cursor_x);
                let y = self.cursor_y;
                for x in (self.cursor_x + count..self.cols).rev() {
                    self.cells[y * self.cols + x] = self.cells[y * self.cols + x - count];
                }
                for x in self.cursor_x..self.cursor_x + count {
                    self.cells[y * self.cols + x] = Cell::default();
                }
            }
            'X' => {
                let count = (param(params, 0, 1) as usize).min(self.cols - self.cursor_x);
                for x in self.cursor_x..self.cursor_x + count {
                    self.erase_cell(x, self.cursor_y);
                }
            }
            'S' => self.scroll_up_region(self.scroll_top, self.scroll_bottom, param(params, 0, 1) as usize, false),
            'T' => self.scroll_down_region(self.scroll_top, self.scroll_bottom, param(params, 0, 1) as usize),
            'r' => {
                let top = param(params, 0, 1) as usize - 1;
                let bottom = (param(params, 1, self.rows as u16) as usize).min(self.rows);
                if top < bottom {
                    self.scroll_top = top;
                    self.scroll_bottom = bottom;
                    self.cursor_x = 0;
                    self.cursor_y = top;
                }
            }
            's' => self.saved = (self.cursor_x, self.cursor_y, self.pen),
            'u' => {
                self.cursor_x = self.saved.0.min(self.cols - 1);
                self.cursor_y = self.saved.1.min(self.rows - 1);
                self.pen = self.saved.2;
            }
            'h' | 'l' if private => {
                let on = action == 'h';
                for mode in params.iter().flatten() {
                    match mode {
                        25 => self.cursor_visible = on,
                        47 | 1047 | 1049 => {
                            if on {
                                self.enter_alt();
                            } else {
                                self.leave_alt();
                            }
                        }
                        _ => {}
                    }
                }
            }
            _ => {}
        }
    }

    fn esc_dispatch(&mut self, _intermediates: &[u8], _ignore: bool, byte: u8) {
        match byte {
            b'D' => self.linefeed(),
            b'E' => {
                self.linefeed();
                self.cursor_x = 0;
            }
            b'M' => self.reverse_index(),
            b'7' => self.saved = (self.cursor_x, self.cursor_y, self.pen),
            b'8' => {
                self.cursor_x = self.saved.0.min(self.cols - 1);
                self.cursor_y = self.saved.1.min(self.rows - 1);
                self.pen = self.saved.2;
            }
            b'c' => {
                self.cells.iter_mut().for_each(|cell| *cell = Cell::default());
                self.pen = Pen::default();
                self.cursor_x = 0;
                self.cursor_y = 0;
                self.scroll_top = 0;
                self.scroll_bottom = self.rows;
                self.wrapped = false;
            }
            _ => {}
        }
    }
}

/// Encodes a grid: `magic, cols, rows, cursor, flags, scrollback count, screen cells, scrollback lines`.
pub fn encode_snapshot(grid: &TermGrid) -> Vec<u8> {
    let mut out = Vec::with_capacity(24 + (grid.cols * grid.rows + grid.scrollback_cells) * 13);
    out.extend_from_slice(&SNAPSHOT_MAGIC.to_le_bytes());
    out.extend_from_slice(&(grid.cols as u16).to_le_bytes());
    out.extend_from_slice(&(grid.rows as u16).to_le_bytes());
    out.extend_from_slice(&(grid.cursor_x as u16).to_le_bytes());
    out.extend_from_slice(&(grid.cursor_y as u16).to_le_bytes());
    let flags = u8::from(grid.cursor_visible) | (u8::from(grid.in_alt) << 1);
    out.push(flags);
    out.extend_from_slice(&((grid.scrollback.len()) as u32).to_le_bytes());
    for cell in &grid.cells {
        encode_cell(&mut out, cell);
    }
    for line in &grid.scrollback {
        out.extend_from_slice(&(line.len() as u32).to_le_bytes());
        for cell in line {
            encode_cell(&mut out, cell);
        }
    }
    out
}

fn encode_cell(out: &mut Vec<u8>, cell: &Cell) {
    out.extend_from_slice(&(cell.ch as u32).to_le_bytes());
    out.extend_from_slice(&cell.fg.to_le_bytes());
    out.extend_from_slice(&cell.bg.to_le_bytes());
    out.push(cell.attrs);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn grid(cols: usize, rows: usize) -> TermGrid {
        TermGrid::new(cols, rows, 100).unwrap()
    }

    fn row_text(grid: &TermGrid, y: usize) -> String {
        (0..grid.size().0).map(|x| grid.cell(x, y).unwrap().ch).collect::<String>().trim_end().to_string()
    }

    #[test]
    fn prints_text_and_advances_the_cursor() {
        let mut g = grid(10, 3);
        g.feed(b"hello");
        assert_eq!(row_text(&g, 0), "hello");
        assert_eq!(g.cursor(), (5, 0));
    }

    #[test]
    fn newline_carriage_return_and_tab() {
        let mut g = grid(20, 3);
        g.feed(b"ab\r\ncd\tX");
        assert_eq!(row_text(&g, 0), "ab");
        assert_eq!(row_text(&g, 1), "cd      X");
        assert_eq!(g.cursor(), (9, 1));
    }

    #[test]
    fn wraps_at_the_last_column() {
        let mut g = grid(5, 3);
        g.feed(b"abcdef");
        assert_eq!(row_text(&g, 0), "abcde");
        assert_eq!(row_text(&g, 1), "f");
        // the cursor stayed on the last column until the next character wrapped
        assert_eq!(g.cursor(), (1, 1));
    }

    #[test]
    fn scrolls_into_the_scrollback() {
        let mut g = TermGrid::new(4, 2, 100).unwrap();
        g.feed(b"1\r\n2\r\n3\r\n4\r\n5");
        assert_eq!(g.scrollback_len(), 3);
        assert_eq!(g.scrollback_line(0).unwrap()[0].ch, '1');
        assert_eq!(g.scrollback_line(2).unwrap()[0].ch, '3');
        assert_eq!(row_text(&g, 0), "4");
        assert_eq!(row_text(&g, 1), "5");
    }

    #[test]
    fn scrollback_is_bounded_by_lines_and_cells() {
        let mut g = TermGrid::new(4, 1, 2).unwrap();
        for i in 0..10 {
            g.feed(format!("{i}\n").as_bytes());
        }
        assert_eq!(g.scrollback_len(), 2);
        // the cell cap is independent of the line cap; a huge max still respects it
        let mut wide = TermGrid::new(MAX_COLS, 1, MAX_SCROLLBACK_LINES).unwrap();
        for _ in 0..(MAX_SCROLLBACK_CELLS / MAX_COLS + 10) {
            wide.feed(b"\n");
        }
        let cells: usize = (0..wide.scrollback_len()).map(|i| wide.scrollback_line(i).unwrap().len()).sum();
        assert!(cells <= MAX_SCROLLBACK_CELLS);
    }

    #[test]
    fn sgr_16_256_and_truecolor() {
        let mut g = grid(20, 2);
        g.feed(b"\x1b[31mR\x1b[0mN");
        assert_eq!(g.cell(0, 0).unwrap().fg, COLOR_INDEXED_TAG | 1);
        assert_eq!(g.cell(1, 0).unwrap().fg, COLOR_DEFAULT);
        g.feed(b"\x1b[38;5;196mX");
        assert_eq!(g.cell(2, 0).unwrap().fg, COLOR_INDEXED_TAG | 196);
        g.feed(b"\x1b[38;2;10;20;30mY");
        assert_eq!(g.cell(3, 0).unwrap().fg, COLOR_RGB_TAG | (10 << 16) | (20 << 8) | 30);
        g.feed(b"\x1b[1;4;44mZ");
        let cell = g.cell(4, 0).unwrap();
        assert_eq!(cell.attrs, ATTR_BOLD | ATTR_UNDERLINE);
        assert_eq!(cell.bg, COLOR_INDEXED_TAG | 4);
    }

    #[test]
    fn cursor_movement_and_positioning() {
        let mut g = grid(10, 5);
        g.feed(b"\x1b[2;3H");
        assert_eq!(g.cursor(), (2, 1));
        g.feed(b"\x1b[A");
        assert_eq!(g.cursor(), (2, 0));
        g.feed(b"\x1b[3B");
        assert_eq!(g.cursor(), (2, 3));
        g.feed(b"\x1b[2D");
        assert_eq!(g.cursor(), (0, 3));
        g.feed(b"\x1b[5G");
        assert_eq!(g.cursor(), (4, 3));
        g.feed(b"\x1b[1;1H");
        assert_eq!(g.cursor(), (0, 0));
    }

    #[test]
    fn erases_lines_and_display() {
        let mut g = grid(5, 3);
        g.feed(b"abcde\r\nfghij\r\nklmno");
        g.feed(b"\x1b[2;3H\x1b[K"); // erase to end of line 2
        assert_eq!(row_text(&g, 1), "fg");
        g.feed(b"\x1b[2J");
        assert!(row_text(&g, 0).is_empty());
        assert!(row_text(&g, 1).is_empty());
        assert!(row_text(&g, 2).is_empty());
    }

    #[test]
    fn insert_and_delete_lines_and_chars() {
        let mut g = grid(5, 3);
        g.feed(b"a\r\nb\r\nc");
        g.feed(b"\x1b[1;1H\x1b[L"); // insert a line at the top
        assert_eq!(row_text(&g, 0), "");
        assert_eq!(row_text(&g, 1), "a");
        g.feed(b"\x1b[2;1H\x1b[M"); // delete it again
        assert_eq!(row_text(&g, 0), "");
        assert_eq!(row_text(&g, 1), "b");
        g.feed(b"\x1b[1;1H\x1b[2P"); // delete two chars
        assert_eq!(row_text(&g, 0), "");
        g.feed(b"\x1b[1;1H\x1b[3@X"); // insert then write
        assert_eq!(row_text(&g, 0), "X");
    }

    #[test]
    fn scroll_region_limits_linefeed() {
        let mut g = grid(5, 4);
        g.feed(b"a\r\nb\r\nc\r\nd");
        g.feed(b"\x1b[2;3r"); // region rows 2..3
        g.feed(b"\x1b[3;1H\n\n");
        // the top row is untouched, the region scrolled twice
        assert_eq!(row_text(&g, 0), "a");
        assert_eq!(row_text(&g, 1), "");
        assert_eq!(row_text(&g, 2), "");
        assert_eq!(row_text(&g, 3), "d");
    }

    #[test]
    fn alternate_screen_restores_the_main_one() {
        let mut g = grid(5, 2);
        g.feed(b"main");
        g.feed(b"\x1b[?1049h");
        assert!(g.in_alt_screen());
        assert_eq!(row_text(&g, 0), "");
        g.feed(b"alt");
        assert_eq!(row_text(&g, 0), "alt");
        g.feed(b"\x1b[?1049l");
        assert!(!g.in_alt_screen());
        assert_eq!(row_text(&g, 0), "main");
    }

    #[test]
    fn resize_in_alternate_screen_keeps_the_main_screen() {
        let mut g = grid(6, 2);
        g.feed(b"main");
        g.feed(b"\x1b[?1049h");
        g.feed(b"alt");
        // grow while the fullscreen program runs
        g.resize(10, 4);
        assert!(g.in_alt_screen());
        assert_eq!(row_text(&g, 0), "alt");
        g.feed(b"\x1b[?1049l");
        assert!(!g.in_alt_screen());
        assert_eq!(g.size(), (10, 4));
        assert_eq!(row_text(&g, 0), "main");
        // shrink while in the alt screen keeps the top-left of the main screen too
        g.feed(b"\x1b[?1049h");
        g.resize(3, 1);
        g.feed(b"\x1b[?1049l");
        assert_eq!(g.size(), (3, 1));
        assert_eq!(row_text(&g, 0), "mai");
    }

    #[test]
    fn cursor_visibility_mode() {
        let mut g = grid(5, 2);
        assert!(g.cursor_visible());
        g.feed(b"\x1b[?25l");
        assert!(!g.cursor_visible());
        g.feed(b"\x1b[?25h");
        assert!(g.cursor_visible());
    }

    #[test]
    fn resize_clamps_and_keeps_the_top_left() {
        let mut g = grid(4, 2);
        g.feed(b"abcd");
        g.resize(1000, 1000);
        assert_eq!(g.size(), (MAX_COLS, MAX_ROWS));
        assert_eq!(row_text(&g, 0), "abcd");
        g.resize(2, 1);
        assert_eq!(g.size(), (2, 1));
        assert_eq!(row_text(&g, 0), "ab");
        // the cursor is clamped into the new size
        assert!(g.cursor().0 < 2 && g.cursor().1 < 1);
        // zero clamps to one, never to an empty grid
        g.resize(0, 0);
        assert_eq!(g.size(), (1, 1));
    }

    #[test]
    fn creation_bounds() {
        assert!(TermGrid::new(0, 1, 0).is_none());
        assert!(TermGrid::new(1, 0, 0).is_none());
        let g = TermGrid::new(9999, 9999, 999_999).unwrap();
        assert_eq!(g.size(), (MAX_COLS, MAX_ROWS));
    }

    #[test]
    fn escape_sequences_survive_a_split_feed() {
        let mut g = grid(5, 2);
        g.feed(b"\x1b[3");
        g.feed(b"1mX");
        assert_eq!(g.cell(0, 0).unwrap().fg, COLOR_INDEXED_TAG | 1);
        assert_eq!(g.cell(0, 0).unwrap().ch, 'X');
    }

    #[test]
    fn snapshot_has_a_header_and_cells() {
        let mut g = grid(3, 2);
        g.feed(b"\x1b[31mab");
        g.feed(b"\r\ncd\r\nef"); // 3 lines on a 2-row grid: one line of scrollback
        let bytes = g.snapshot();
        assert_eq!(u32::from_le_bytes(bytes[0..4].try_into().unwrap()), SNAPSHOT_MAGIC);
        assert_eq!(u16::from_le_bytes(bytes[4..6].try_into().unwrap()), 3);
        assert_eq!(u16::from_le_bytes(bytes[6..8].try_into().unwrap()), 2);
        assert_eq!(u32::from_le_bytes(bytes[13..17].try_into().unwrap()), 1);
        // first screen cell: 'c' (the first line scrolled off)
        let ch = u32::from_le_bytes(bytes[17..21].try_into().unwrap());
        assert_eq!(char::from_u32(ch).unwrap(), 'c');
        let fg = u32::from_le_bytes(bytes[21..25].try_into().unwrap());
        assert_eq!(fg, COLOR_INDEXED_TAG | 1);
    }

    #[test]
    fn insert_delete_lines_outside_the_scroll_region_are_no_ops() {
        let mut g = grid(5, 5);
        g.feed(b"\x1b[2;3r"); // region rows 2..3
        g.feed(b"\x1b[5;1H"); // cursor below the region
        g.feed(b"\x1b[L\x1b[M\x1b[S\x1b[T");
        assert_eq!(g.size(), (5, 5));
    }

    #[test]
    fn arbitrary_bytes_never_panic() {
        let mut g = TermGrid::new(20, 5, 10).unwrap();
        let mut state = 0x1234_5678u32;
        for round in 0..200 {
            let mut chunk = Vec::with_capacity(64);
            for _ in 0..64 {
                state = state.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                chunk.push((state >> 24) as u8);
            }
            g.feed(&chunk);
            if round % 50 == 0 {
                g.resize(10 + round % 30, 3 + round % 10);
            }
        }
        let _ = g.snapshot();
    }

    #[test]
    fn reset_clears_the_screen_and_pen() {
        let mut g = grid(5, 2);
        g.feed(b"\x1b[31mabc\x1bc");
        assert_eq!(row_text(&g, 0), "");
        g.feed(b"x");
        assert_eq!(g.cell(0, 0).unwrap().fg, COLOR_DEFAULT);
    }
}
