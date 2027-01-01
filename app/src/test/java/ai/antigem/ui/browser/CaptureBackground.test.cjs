// Run with node --test. Exercise the shipped script using geometry, without a WebView.
const test = require('node:test')
const assert = require('node:assert/strict')
const { readFileSync } = require('node:fs')
const { resolve } = require('node:path')
const path = resolve(__dirname, '../../../../../../main/java/ai/antigem/ui/browser/CaptureHost.kt')
const script = readFileSync(path, 'utf8').split('internal fun solidBackgroundScript')[1].split('"""')[1]
const red = 'rgb(255, 0, 0)'
const rect = { left: 0, top: 0, right: 360, bottom: 640, width: 360, height: 640 }

function evidence({ box = {}, style = {}, parentStyle = {}, text, full = false, offset = 0 } = {}) {
  const defaults = {
    backgroundColor: 'rgba(0, 0, 0, 0)', backgroundClip: 'border-box', backgroundImage: 'none',
    boxShadow: 'none', clipPath: 'none', transform: 'none', perspective: 'none', opacity: '1',
    mixBlendMode: 'normal', borderRadius: '0px', filter: 'none', outlineStyle: 'none',
    contain: 'none', overflowX: 'visible', overflowY: 'visible', content: 'none'
  }
  function element(parentElement, css, bounds = rect) {
    return {
      parentElement, style: { ...defaults, ...css }, scrollWidth: 360, scrollHeight: 1280,
      matches: () => false, getBoundingClientRect: () => bounds, getClientRects: () => [bounds]
    }
  }
  const root = element(null, {})
  const body = element(root, parentStyle)
  const cover = element(body, { backgroundColor: red, ...style }, { ...rect, ...box })
  const nodes = [body, cover]
  const label = { nodeType: 3, data: 'content' }
  if (text === 'before') nodes.splice(1, 0, label)
  if (text === 'after') nodes.push(label)
  const document = {
    body, documentElement: root, readyState: 'complete',
    createTreeWalker: () => ({ nextNode: () => nodes.shift() }),
    createRange: () => ({ selectNodeContents() {}, getClientRects: () => [rect] })
  }
  const window = { scrollX: 0, scrollY: 0, visualViewport: {
    width: 360, height: 640, offsetLeft: 0, offsetTop: offset
  } }
  const evaluate = Function('document', 'window', 'NodeFilter', 'getComputedStyle', 'innerWidth', 'innerHeight',
    'return ' + script.trim().replace('$fullPage', String(full)))
  return evaluate(document, window, { SHOW_ELEMENT: 1, SHOW_TEXT: 4 }, n => n.style, 360, 640)
}

test('opaque red div covers the viewport over a transparent body', () => {
  assert.equal(evidence(), 0xff0000)
  assert.equal(evidence({ full: true, box: { bottom: 1280, height: 1280 } }), 0xff0000)
})

test('partial coverage, visual viewport offsets and document extent', () => {
  assert.equal(evidence({ box: { right: 359.9, width: 359.9 } }), null)
  assert.equal(evidence({ offset: 1 }), null)
  assert.equal(evidence({ full: true }), null)
})

test('a covering box cannot erase foreground evidence or rely on clipped paint', () => {
  for (const text of ['before', 'after']) assert.equal(evidence({ text }), null)
  for (const style of [{ opacity: '0.5' }, { borderRadius: '12px' }, { clipPath: 'circle(50%)' },
    { backgroundColor: 'rgba(255, 0, 0, 0.5)' }, { backgroundClip: 'content-box' }]) {
    assert.equal(evidence({ style }), null)
  }
  assert.equal(evidence({ parentStyle: { overflowY: 'hidden' } }), null)
})
