import test from 'node:test';
import assert from 'node:assert/strict';
import { elementToSvgTag, exportToSvgString } from '../js/features/export/export-svg.js';
import { getFontFamilyName } from '../js/features/drawing/text.js';

test('rejects SVG attribute injection payloads across numeric and point fields', () => {
  const maliciousElements = [
    {
      id: 'bad-width',
      type: 'rectangle',
      x: 10,
      y: 20,
      width: '10" onload="alert(1)',
      height: 50
    },
    {
      id: 'bad-coords',
      type: 'ellipse',
      x: '0" onmouseover="alert(1)',
      y: 10,
      width: 40,
      height: 40
    },
    {
      id: 'bad-opacity',
      type: 'diamond',
      x: 0,
      y: 0,
      width: 40,
      height: 40,
      opacity: '100" onclick="alert(1)'
    },
    {
      id: 'bad-angle',
      type: 'rectangle',
      x: 0,
      y: 0,
      width: 40,
      height: 40,
      angle: '1)" onload="alert(1)'
    },
    {
      id: 'bad-font',
      type: 'text',
      x: 10,
      y: 10,
      width: 100,
      height: 20,
      text: 'hi',
      fontSize: '20" onload="alert(1)'
    },
    {
      id: 'bad-lineheight',
      type: 'text',
      x: 10,
      y: 10,
      width: 100,
      height: 20,
      text: 'hi',
      lineHeight: '1.2" onload="alert(1)'
    },
    {
      id: 'bad-inf-nan',
      type: 'rectangle',
      x: Number.POSITIVE_INFINITY,
      y: Number.NaN,
      width: 50,
      height: 50
    },
    {
      id: 'bad-points-str',
      type: 'freedraw',
      x: 10,
      y: 10,
      width: 10,
      height: 10,
      points: [[0, 0], [5, '10" onload="alert(1)']]
    },
    {
      id: 'bad-points-malformed',
      type: 'line',
      x: 10,
      y: 10,
      width: 20,
      height: 20,
      points: [[0]]
    },
    {
      id: 'bad-type',
      type: 'foreignObject',
      x: 10,
      y: 10,
      width: 100,
      height: 100
    }
  ];

  for (const el of maliciousElements) {
    assert.equal(elementToSvgTag(el, 0, 0), '', `Expected rejection for ${el.id}`);
  }

  const svg = exportToSvgString(maliciousElements, { backgroundColor: '#fff" onload="alert(1)' });
  assert.doesNotMatch(svg, /onload=/i);
  assert.doesNotMatch(svg, /onclick=/i);
  assert.doesNotMatch(svg, /onmouseover=/i);
  assert.doesNotMatch(svg, /NaN|Infinity/i);
  assert.match(svg, /^<\?xml version="1\.0" encoding="UTF-8"\?>/);
});

test('sanitizes malicious colors while still preserving valid geometry', () => {
  const el = {
    id: 'bad-color-rect',
    type: 'rectangle',
    x: 10,
    y: 20,
    width: 100,
    height: 60,
    strokeColor: 'red" onload="alert(1)',
    backgroundColor: 'blue" onclick="alert(1)'
  };

  const tag = elementToSvgTag(el, 0, 0);
  assert.match(tag, /^<rect /);
  assert.doesNotMatch(tag, /onload=|onclick=/i);
  assert.match(tag, /stroke="#1e1e24"/);
  assert.match(tag, /fill="none"/);
});

test('exports legitimate shapes, arrows, freedraw strokes, and escaped text accurately', () => {
  const elements = [
    {
      id: 'rect-1',
      type: 'rectangle',
      x: 10,
      y: 20,
      width: 100,
      height: 50,
      strokeColor: '#28745b',
      backgroundColor: '#e9e6e1',
      strokeWidth: 2,
      opacity: 90
    },
    {
      id: 'ellipse-1',
      type: 'ellipse',
      x: 150,
      y: 20,
      width: 80,
      height: 80,
      strokeColor: '#1e1e24',
      backgroundColor: 'transparent'
    },
    {
      id: 'arrow-1',
      type: 'arrow',
      x: 20,
      y: 120,
      width: 90,
      height: 30,
      points: [[0, 0], [90, 30]],
      strokeColor: '#1e1e24',
      strokeWidth: 2
    },
    {
      id: 'free-1',
      type: 'freedraw',
      x: 200,
      y: 150,
      width: 20,
      height: 20,
      points: [[0, 0], [10, 12], [20, 20]],
      strokeColor: '#c0392b'
    },
    {
      id: 'text-1',
      type: 'text',
      x: 50,
      y: 220,
      width: 140,
      height: 30,
      text: '<script>alert("xss")</script> & ok',
      fontSize: 20,
      fontFamily: 1,
      lineHeight: 1.25,
      strokeColor: '#1e1e24'
    }
  ];

  const svg = exportToSvgString(elements);
  assert.match(svg, /<rect /);
  assert.match(svg, /<ellipse /);
  assert.match(svg, /<polygon /);
  assert.match(svg, /<path d="M /);
  assert.match(svg, /<text /);
  assert.match(svg, /&lt;script&gt;alert\(&quot;xss&quot;\)&lt;\/script&gt; &amp; ok/);
  assert.doesNotMatch(svg, /<script>/i);
});

test('validates fontFamily against string allowlist and rejects malicious or out-of-range values', () => {
  const maliciousFonts = [
    'Caveat" onload="alert(1)',
    '<svg onload=alert(1)>',
    'Inter; background:url(javascript:alert(1))',
    'a'.repeat(100),
    'UnknownEvilFont',
    99,
    1.5,
    Number.NaN,
    true,
    { family: 'Inter' }
  ];

  for (const fontFamily of maliciousFonts) {
    const tag = elementToSvgTag({
      id: 'bad-font-family',
      type: 'text',
      x: 10,
      y: 20,
      width: 80,
      height: 24,
      text: 'Test',
      fontFamily
    }, 0, 0);
    assert.equal(tag, '', `Expected rejection for fontFamily: ${String(fontFamily)}`);
  }

  const validFonts = [
    ['Caveat', 'Caveat'],
    ['Inter', 'Inter'],
    ['Courier New', 'Courier New'],
    ['monospace', 'Courier New'],
    ['2', 'Inter'],
    [3, 'Courier New']
  ];

  for (const [fontFamily, expectedStackFragment] of validFonts) {
    const tag = elementToSvgTag({
      id: 'ok-font-family',
      type: 'text',
      x: 10,
      y: 20,
      width: 80,
      height: 24,
      text: 'Hello',
      fontFamily
    }, 0, 0);
    assert.match(tag, /^<text /);
    assert.ok(tag.includes(expectedStackFragment), `Expected ${expectedStackFragment} in ${tag}`);
    assert.ok(getFontFamilyName(fontFamily).includes(expectedStackFragment));
  }
});

