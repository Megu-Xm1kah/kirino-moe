//! RGBA8888 image downscaling for `ImageShrinker.kt` (Phase 12).
//!
//! Two filters over raw RGBA8888 pixels:
//! - area averaging (box filter, exact for any integer ratio, the default for big photos);
//! - bilinear sampling (fixed point, smoother for small reductions).
//!
//! Every dimension is bounds-checked (`1..=16384`) and every size is computed with `checked_mul`, so a hostile
//! width/height cannot overflow into a short buffer read or a huge allocation.

/// Largest accepted width or height.
pub const MAX_SIDE: u32 = 16_384;

/// Largest accepted output buffer.
pub const MAX_OUTPUT: usize = 64 * 1024 * 1024;

/// Largest accepted input plus output buffer together.
pub const MAX_COMBINED: usize = 128 * 1024 * 1024;

/// Filter ids shared with `NativeImageShrink.kt`.
pub const FILTER_AREA: u8 = 0;
pub const FILTER_BILINEAR: u8 = 1;

/// Whether `filter` is one of the [`FILTER_AREA`] / [`FILTER_BILINEAR`] ids.
pub fn is_valid_filter(filter: u8) -> bool {
    matches!(filter, FILTER_AREA | FILTER_BILINEAR)
}

/// Byte length of a `width x height` RGBA8888 buffer, or None when a dimension is zero/too large or the
/// multiplication would overflow.
pub fn checked_rgba_len(width: u32, height: u32) -> Option<usize> {
    if width == 0 || height == 0 || width > MAX_SIDE || height > MAX_SIDE {
        return None;
    }
    (width as usize).checked_mul(height as usize)?.checked_mul(4)
}

/// Validates a downscale request before any buffer is copied or allocated: dimensions, the filter id, the
/// output cap and the combined input+output cap. Returns `(source byte length, destination byte length)`.
pub fn plan(src_w: u32, src_h: u32, dst_w: u32, dst_h: u32, filter: u8) -> Option<(usize, usize)> {
    if !is_valid_filter(filter) {
        return None;
    }
    let src_len = checked_rgba_len(src_w, src_h)?;
    let dst_len = checked_rgba_len(dst_w, dst_h)?;
    if dst_w > src_w || dst_h > src_h {
        return None;
    }
    if dst_len > MAX_OUTPUT || src_len.checked_add(dst_len)? > MAX_COMBINED {
        return None;
    }
    Some((src_len, dst_len))
}

#[inline]
fn pixel(src: &[u8], width: u32, x: u32, y: u32) -> [u32; 4] {
    let offset = ((y as usize * width as usize) + x as usize) * 4;
    [
        u32::from(src[offset]),
        u32::from(src[offset + 1]),
        u32::from(src[offset + 2]),
        u32::from(src[offset + 3]),
    ]
}

/// Downscales RGBA8888 `src` (`src_w x src_h`) to `dst_w x dst_h` with `filter`.
///
/// None when a dimension is invalid (0, above [`MAX_SIDE`], or larger than the source), the source is shorter
/// than `src_w * src_h * 4`, or the filter id is unknown. The result is exactly `dst_w * dst_h * 4` bytes.
pub fn downscale(src: &[u8], src_w: u32, src_h: u32, dst_w: u32, dst_h: u32, filter: u8) -> Option<Vec<u8>> {
    let (src_len, dst_len) = plan(src_w, src_h, dst_w, dst_h, filter)?;
    if src.len() < src_len {
        return None;
    }
    // fallible allocation: a hostile size returns None instead of aborting on OOM
    let mut out = Vec::new();
    out.try_reserve_exact(dst_len).ok()?;
    out.resize(dst_len, 0);
    match filter {
        FILTER_AREA => area(src, src_w, src_h, &mut out, dst_w, dst_h),
        FILTER_BILINEAR => bilinear(src, src_w, src_h, &mut out, dst_w, dst_h),
        _ => return None,
    }
    Some(out)
}

/// Exact box average: every destination pixel is the average of its source rectangle, in u64 so no sum of
/// 16384 x 16384 pixels can overflow.
fn area(src: &[u8], src_w: u32, src_h: u32, out: &mut [u8], dst_w: u32, dst_h: u32) {
    for dy in 0..dst_h {
        let y0 = (u64::from(dy) * u64::from(src_h) / u64::from(dst_h)) as u32;
        let y1 = ((u64::from(dy) + 1) * u64::from(src_h) / u64::from(dst_h)).max(u64::from(y0) + 1) as u32;
        for dx in 0..dst_w {
            let x0 = (u64::from(dx) * u64::from(src_w) / u64::from(dst_w)) as u32;
            let x1 = ((u64::from(dx) + 1) * u64::from(src_w) / u64::from(dst_w)).max(u64::from(x0) + 1) as u32;
            let mut sum = [0u64; 4];
            for y in y0..y1.min(src_h) {
                for x in x0..x1.min(src_w) {
                    let p = pixel(src, src_w, x, y);
                    for c in 0..4 {
                        sum[c] += u64::from(p[c]);
                    }
                }
            }
            let count = u64::from((x1.min(src_w) - x0) * (y1.min(src_h) - y0));
            let offset = ((dy as usize * dst_w as usize) + dx as usize) * 4;
            for c in 0..4 {
                // rounded average
                out[offset + c] = ((sum[c] + count / 2) / count) as u8;
            }
        }
    }
}

/// Bilinear sampling at pixel centers, 16.16 fixed point. The weights are u32 and every product fits u64
/// (255 * 65536 * 65536), so nothing can overflow.
fn bilinear(src: &[u8], src_w: u32, src_h: u32, out: &mut [u8], dst_w: u32, dst_h: u32) {
    const ONE: u64 = 1 << 16;
    for dy in 0..dst_h {
        // center of the destination pixel mapped back to the source, clamped to the image
        let fy = ((u64::from(dy) * 2 + 1) * u64::from(src_h) * ONE / (u64::from(dst_h) * 2)) as i64 - (ONE as i64 / 2);
        let fy = fy.clamp(0, ((src_h - 1) as i64) * ONE as i64) as u64;
        let y0 = (fy / ONE) as u32;
        let y1 = (y0 + 1).min(src_h - 1);
        let wy = fy % ONE;
        for dx in 0..dst_w {
            let fx = ((u64::from(dx) * 2 + 1) * u64::from(src_w) * ONE / (u64::from(dst_w) * 2)) as i64 - (ONE as i64 / 2);
            let fx = fx.clamp(0, ((src_w - 1) as i64) * ONE as i64) as u64;
            let x0 = (fx / ONE) as u32;
            let x1 = (x0 + 1).min(src_w - 1);
            let wx = fx % ONE;
            let p00 = pixel(src, src_w, x0, y0);
            let p10 = pixel(src, src_w, x1, y0);
            let p01 = pixel(src, src_w, x0, y1);
            let p11 = pixel(src, src_w, x1, y1);
            let offset = ((dy as usize * dst_w as usize) + dx as usize) * 4;
            for c in 0..4 {
                let top = u64::from(p00[c]) * (ONE - wx) + u64::from(p10[c]) * wx;
                let bottom = u64::from(p01[c]) * (ONE - wx) + u64::from(p11[c]) * wx;
                let value = (top * (ONE - wy) + bottom * wy + (1 << 31)) >> 32;
                out[offset + c] = value.min(255) as u8;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rgba(r: u8, g: u8, b: u8, a: u8) -> [u8; 4] {
        [r, g, b, a]
    }

    #[test]
    fn two_by_two_to_one_averages() {
        let src = [rgba(0, 0, 0, 255), rgba(100, 200, 50, 255), rgba(200, 100, 250, 255), rgba(255, 255, 255, 255)].concat();
        let out = downscale(&src, 2, 2, 1, 1, FILTER_AREA).unwrap();
        assert_eq!(out, rgba(139, 139, 139, 255));
        let smooth = downscale(&src, 2, 2, 1, 1, FILTER_BILINEAR).unwrap();
        // the destination center sits between all four pixels
        assert_eq!(smooth, rgba(139, 139, 139, 255));
    }

    #[test]
    fn constant_image_stays_constant() {
        let src = vec![9u8; 8 * 8 * 4];
        for filter in [FILTER_AREA, FILTER_BILINEAR] {
            let out = downscale(&src, 8, 8, 3, 5, filter).unwrap();
            assert_eq!(out.len(), 3 * 5 * 4);
            assert!(out.iter().all(|b| *b == 9));
        }
    }

    #[test]
    fn area_average_is_exact_for_a_gradient() {
        // 4x4 single-channel gradient, 4x2 -> one output pixel per 1x2 block
        let mut src = Vec::new();
        for y in 0..4u8 {
            for x in 0..4u8 {
                src.extend_from_slice(&rgba(x * 10, y * 10, 0, 255));
            }
        }
        let out = downscale(&src, 4, 4, 2, 2, FILTER_AREA).unwrap();
        // block x in 0..2, y in 0..2: r = (0 + 10)/2 = 5, g = (0 + 10)/2 = 5, a = 255
        assert_eq!(&out[0..4], &[5, 5, 0, 255]);
        // block x in 2..4, y in 2..4: r = (20 + 30)/2 = 25, g = 25
        assert_eq!(&out[3 * 4..4 * 4], &[25, 25, 0, 255]);
    }

    #[test]
    fn alpha_is_averaged_too() {
        let src = [rgba(0, 0, 0, 0), rgba(0, 0, 0, 255), rgba(0, 0, 0, 0), rgba(0, 0, 0, 255)].concat();
        let out = downscale(&src, 2, 2, 1, 1, FILTER_AREA).unwrap();
        assert_eq!(out[3], 128);
    }

    #[test]
    fn identity_copy_is_exact() {
        let src: Vec<u8> = (0..16 * 16 * 4).map(|i| (i % 251) as u8).collect();
        assert_eq!(downscale(&src, 16, 16, 16, 16, FILTER_AREA).unwrap(), src);
        assert_eq!(downscale(&src, 16, 16, 16, 16, FILTER_BILINEAR).unwrap(), src);
    }

    #[test]
    fn bounds_are_rejected() {
        let src = vec![0u8; 4 * 4 * 4];
        assert!(downscale(&src, 0, 4, 1, 1, FILTER_AREA).is_none());
        assert!(downscale(&src, 4, 4, 0, 1, FILTER_AREA).is_none());
        assert!(downscale(&src, 4, 4, 5, 1, FILTER_AREA).is_none());
        assert!(downscale(&src, 4, 4, 1, 5, FILTER_AREA).is_none());
        assert!(downscale(&src, 4, 4, 1, 1, 99).is_none());
        // source shorter than width * height * 4
        assert!(downscale(&src[..15], 4, 4, 1, 1, FILTER_AREA).is_none());
    }

    #[test]
    fn oversized_dimensions_are_rejected_without_overflow() {
        assert!(checked_rgba_len(MAX_SIDE + 1, 1).is_none());
        assert!(checked_rgba_len(u32::MAX, u32::MAX).is_none());
        assert_eq!(checked_rgba_len(4, 4), Some(64));
        let src = vec![0u8; 4 * 4 * 4];
        assert!(downscale(&src, 4, 4, MAX_SIDE + 1, 1, FILTER_AREA).is_none());
    }

    #[test]
    fn plan_rejects_bad_filters_and_oversized_buffers() {
        assert_eq!(plan(4, 4, 2, 2, FILTER_AREA), Some((64, 16)));
        // an unknown filter is rejected before any allocation
        assert!(plan(4, 4, 2, 2, 99).is_none());
        assert!(downscale(&[0u8; 64], 4, 4, 2, 2, 99).is_none());
        // upscaling is not a downscale
        assert!(plan(4, 4, 5, 2, FILTER_AREA).is_none());
        // 4097 x 4096 x 4 is just over the 64 MiB output cap
        assert!(plan(4097, 4096, 4097, 4096, FILTER_AREA).is_none());
        // two 64 MiB buffers exactly fill the 128 MiB combined cap
        assert!(plan(4096, 4096, 4096, 4096, FILTER_AREA).is_some());
        // 16384 x 16384 x 4 alone is 1 GiB, over the combined cap
        assert!(plan(MAX_SIDE, MAX_SIDE, 1, 1, FILTER_AREA).is_none());
    }
}
