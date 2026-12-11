// ============================================================================
// SVG Export Module
// Converts Excalidraw scene elements into standalone, scalable vector XML markup.
// Reference: packages/excalidraw/scene/export.ts in Excalidraw
// ============================================================================

import { getSceneBounds } from './export-png.js';

const ALLOWED_SVG_TYPES = new Set([
  'rectangle',
  'ellipse',
  'diamond',
  'line',
  'arrow',
  'freedraw',
  'text'
]);

const SAFE_COLOR_PATTERN = /^[#a-zA-Z0-9(),.\s%-]{1,64}$/;
const MAX_FONT_FAMILY_LENGTH = 64;
const DANGEROUS_FONT_PATTERN = /[<>"';=()]|\bon[a-z]+\s*=/i;

const SAFE_FONT_FAMILY_STACKS = new Map([
  ['1', "'Caveat', cursive, sans-serif"],
  ['caveat', "'Caveat', cursive, sans-serif"],
  ['virgil', "'Caveat', cursive, sans-serif"],
  ['hand-drawn', "'Caveat', cursive, sans-serif"],
  ['2', "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif"],
  ['inter', "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif"],
  ['helvetica', "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif"],
  ['arial', "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif"],
  ['sans-serif', "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif"],
  ['3', "'Courier New', Courier, monospace"],
  ['courier', "'Courier New', Courier, monospace"],
  ['courier new', "'Courier New', Courier, monospace"],
  ['cascadia', "'Courier New', Courier, monospace"],
  ['monospace', "'Courier New', Courier, monospace"]
]);

// Escapes special characters for XML/SVG safety.
function escapeXml(unsafe) {
  if (typeof unsafe !== 'string') return '';
  return unsafe
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

function isFiniteNumber(value) {
  return typeof value === 'number' && Number.isFinite(value);
}

function readOptionalFiniteNumber(value, fallback, min = -1_000_000, max = 1_000_000) {
  if (value === undefined || value === null) {
    return fallback;
  }
  if (!isFiniteNumber(value) || value < min || value > max) {
    return null;
  }
  return value;
}

function sanitizeColor(value, fallback) {
  if (typeof value !== 'string') return fallback;
  const trimmed = value.trim();
  if (!trimmed || !SAFE_COLOR_PATTERN.test(trimmed)) {
    return fallback;
  }
  return trimmed;
}

function sanitizeFontFamily(value) {
  if (value === undefined || value === null) {
    return SAFE_FONT_FAMILY_STACKS.get('1');
  }
  let candidate;
  if (typeof value === 'string') {
    candidate = value.trim();
  } else if (Number.isInteger(value) && value >= 1 && value <= 3) {
    candidate = String(value);
  } else {
    return null;
  }

  if (!candidate || candidate.length > MAX_FONT_FAMILY_LENGTH) {
    return null;
  }
  if (DANGEROUS_FONT_PATTERN.test(candidate)) {
    return null;
  }
  return SAFE_FONT_FAMILY_STACKS.get(candidate.toLowerCase()) || null;
}

function validateAndCopyPoints(points) {
  if (!Array.isArray(points) || points.length > 20_000) {
    return null;
  }
  const clean = [];
  for (const pt of points) {
    if (
      !Array.isArray(pt) ||
      pt.length < 2 ||
      !isFiniteNumber(pt[0]) ||
      !isFiniteNumber(pt[1]) ||
      Math.abs(pt[0]) > 1_000_000 ||
      Math.abs(pt[1]) > 1_000_000
    ) {
      return null;
    }
    clean.push([pt[0], pt[1]]);
  }
  return clean;
}

function sanitizeElementForSvg(element) {
  if (!element || typeof element !== 'object' || element.isDeleted) {
    return null;
  }
  if (typeof element.type !== 'string' || !ALLOWED_SVG_TYPES.has(element.type)) {
    return null;
  }

  if (!isFiniteNumber(element.x) || !isFiniteNumber(element.y)) {
    return null;
  }
  if (Math.abs(element.x) > 1_000_000 || Math.abs(element.y) > 1_000_000) {
    return null;
  }

  const width = readOptionalFiniteNumber(element.width, 0, -1_000_000, 1_000_000);
  const height = readOptionalFiniteNumber(element.height, 0, -1_000_000, 1_000_000);
  const strokeWidth = readOptionalFiniteNumber(element.strokeWidth, 2, 0.1, 200);
  const opacityRaw = readOptionalFiniteNumber(element.opacity, 100, 0, 100);
  const angle = readOptionalFiniteNumber(element.angle, 0, -100, 100);

  if (
    width === null ||
    height === null ||
    strokeWidth === null ||
    opacityRaw === null ||
    angle === null
  ) {
    return null;
  }

  let points;
  if (element.points !== undefined && element.points !== null) {
    points = validateAndCopyPoints(element.points);
    if (points === null) {
      return null;
    }
  }

  let fontSize = 20;
  let lineHeight = 1.25;
  let fontFamilyCss = SAFE_FONT_FAMILY_STACKS.get('1');
  if (element.type === 'text') {
    const parsedFontSize = readOptionalFiniteNumber(element.fontSize, 20, 1, 1000);
    const parsedLineHeight = readOptionalFiniteNumber(element.lineHeight, 1.25, 0.2, 20);
    const parsedFontFamily = sanitizeFontFamily(element.fontFamily);
    if (parsedFontSize === null || parsedLineHeight === null || parsedFontFamily === null) {
      return null;
    }
    fontSize = parsedFontSize;
    lineHeight = parsedLineHeight;
    fontFamilyCss = parsedFontFamily;
  }

  return {
    ...element,
    width,
    height,
    strokeWidth,
    opacity: opacityRaw,
    angle,
    points,
    fontSize,
    lineHeight,
    fontFamilyCss,
    strokeColor: sanitizeColor(element.strokeColor, '#1e1e24'),
    backgroundColor: sanitizeColor(element.backgroundColor, 'transparent')
  };
}

// Converts a single Excalidraw element to its corresponding SVG markup string.
export function elementToSvgTag(rawElement, originX = 0, originY = 0) {
  const element = sanitizeElementForSvg(rawElement);
  if (!element) return '';

  const safeOriginX = isFiniteNumber(originX) ? originX : 0;
  const safeOriginY = isFiniteNumber(originY) ? originY : 0;

  const x = element.x - safeOriginX;
  const y = element.y - safeOriginY;
  const width = element.width;
  const height = element.height;
  const stroke = element.strokeColor;
  const fill = element.backgroundColor && element.backgroundColor !== 'transparent' ? element.backgroundColor : 'none';
  const strokeWidth = element.strokeWidth;
  const opacity = element.opacity / 100;

  let dashArrayAttr = '';
  if (element.strokeStyle === 'dashed') {
    dashArrayAttr = 'stroke-dasharray="8 8"';
  } else if (element.strokeStyle === 'dotted') {
    dashArrayAttr = 'stroke-dasharray="3 4"';
  }

  let transformAttr = '';
  if (element.angle !== 0) {
    const cx = x + width / 2;
    const cy = y + height / 2;
    const deg = (element.angle * 180) / Math.PI;
    if (isFiniteNumber(cx) && isFiniteNumber(cy) && isFiniteNumber(deg)) {
      transformAttr = `transform="rotate(${deg} ${cx} ${cy})"`;
    }
  }

  const commonAttrs = `stroke="${escapeXml(stroke)}" fill="${escapeXml(fill)}" stroke-width="${strokeWidth}" opacity="${opacity}" stroke-linecap="round" stroke-linejoin="round" ${dashArrayAttr} ${transformAttr}`.trim();

  switch (element.type) {
    case 'rectangle': {
      const rx = 6;
      return `<rect x="${x}" y="${y}" width="${width}" height="${height}" rx="${rx}" ${commonAttrs} />`;
    }

    case 'ellipse': {
      const cx = x + width / 2;
      const cy = y + height / 2;
      const rx = Math.abs(width) / 2;
      const ry = Math.abs(height) / 2;
      return `<ellipse cx="${cx}" cy="${cy}" rx="${rx}" ry="${ry}" ${commonAttrs} />`;
    }

    case 'diamond': {
      const cx = x + width / 2;
      const cy = y + height / 2;
      const p1 = `${cx},${y}`;
      const p2 = `${x + width},${cy}`;
      const p3 = `${cx},${y + height}`;
      const p4 = `${x},${cy}`;
      return `<polygon points="${p1} ${p2} ${p3} ${p4}" ${commonAttrs} />`;
    }

    case 'line': {
      if (Array.isArray(element.points) && element.points.length >= 2) {
        const pointsStr = element.points.map(([px, py]) => `${x + px},${y + py}`).join(' ');
        return `<polyline points="${pointsStr}" ${commonAttrs} fill="none" />`;
      }
      return `<line x1="${x}" y1="${y}" x2="${x + width}" y2="${y + height}" ${commonAttrs} />`;
    }

    case 'arrow': {
      const p1x = x;
      const p1y = y;
      const p2x = x + width;
      const p2y = y + height;

      // Calculate arrowhead tip
      const arrowAngle = Math.atan2(height, width);
      const arrowLen = Math.min(20, Math.max(12, strokeWidth * 6));
      const tip1X = p2x - arrowLen * Math.cos(arrowAngle - Math.PI / 6);
      const tip1Y = p2y - arrowLen * Math.sin(arrowAngle - Math.PI / 6);
      const tip2X = p2x - arrowLen * Math.cos(arrowAngle + Math.PI / 6);
      const tip2Y = p2y - arrowLen * Math.sin(arrowAngle + Math.PI / 6);

      return `
        <g ${transformAttr}>
          <line x1="${p1x}" y1="${p1y}" x2="${p2x}" y2="${p2y}" stroke="${escapeXml(stroke)}" stroke-width="${strokeWidth}" stroke-linecap="round" opacity="${opacity}" ${dashArrayAttr} />
          <polygon points="${p2x},${p2y} ${tip1X},${tip1Y} ${tip2X},${tip2Y}" fill="${escapeXml(stroke)}" stroke="${escapeXml(stroke)}" stroke-width="1" opacity="${opacity}" />
        </g>
      `.trim();
    }

    case 'freedraw': {
      if (!Array.isArray(element.points) || element.points.length === 0) return '';
      if (element.points.length === 1) {
        const [px, py] = element.points[0];
        return `<circle cx="${x + px}" cy="${y + py}" r="${strokeWidth}" fill="${escapeXml(stroke)}" opacity="${opacity}" />`;
      }

      let d = `M ${x + element.points[0][0]} ${y + element.points[0][1]}`;
      for (let i = 1; i < element.points.length - 1; i++) {
        const midX = (element.points[i][0] + element.points[i + 1][0]) / 2;
        const midY = (element.points[i][1] + element.points[i + 1][1]) / 2;
        d += ` Q ${x + element.points[i][0]} ${y + element.points[i][1]}, ${x + midX} ${y + midY}`;
      }
      const lastPt = element.points[element.points.length - 1];
      d += ` L ${x + lastPt[0]} ${y + lastPt[1]}`;

      return `<path d="${d}" stroke="${escapeXml(stroke)}" fill="none" stroke-width="${strokeWidth}" stroke-linecap="round" stroke-linejoin="round" opacity="${opacity}" />`;
    }

    case 'text': {
      const textContent = typeof element.text === 'string' ? element.text : '';
      const lines = textContent.split('\n');
      const fontSize = element.fontSize;
      const fontFamilyCss = element.fontFamilyCss;
      const lineHeightMultiplier = element.lineHeight;
      const lineHeightPx = fontSize * lineHeightMultiplier;

      const tspans = lines.map((line, idx) => {
        const dy = idx === 0 ? fontSize * 0.85 : lineHeightPx;
        return `<tspan x="${x}" dy="${dy}">${escapeXml(line)}</tspan>`;
      }).join('');

      return `<text x="${x}" y="${y}" font-family="${escapeXml(fontFamilyCss)}" font-size="${fontSize}" fill="${escapeXml(stroke)}" opacity="${opacity}" ${transformAttr}>${tspans}</text>`;
    }

    default:
      return '';
  }
}

// Converts elements to a complete, standalone SVG document string.
export function exportToSvgString(elements, options = {}) {
  const {
    withBackground = true,
    backgroundColor = '#ffffff',
    padding = 30
  } = options;

  const safePadding = readOptionalFiniteNumber(padding, 30, 0, 500) ?? 30;
  const safeBackground = sanitizeColor(backgroundColor, '#ffffff');
  const validElements = Array.isArray(elements)
    ? elements.map(sanitizeElementForSvg).filter(Boolean)
    : [];
  const rawBounds = getSceneBounds(validElements, safePadding);
  const minX = isFiniteNumber(rawBounds?.minX) ? rawBounds.minX : 0;
  const minY = isFiniteNumber(rawBounds?.minY) ? rawBounds.minY : 0;
  const width = isFiniteNumber(rawBounds?.width) && rawBounds.width > 0 ? rawBounds.width : 400;
  const height = isFiniteNumber(rawBounds?.height) && rawBounds.height > 0 ? rawBounds.height : 300;

  let bgRect = '';
  if (withBackground && safeBackground && safeBackground !== 'transparent') {
    bgRect = `<rect width="${width}" height="${height}" fill="${escapeXml(safeBackground)}" />`;
  }

  const elementsSvg = validElements
    .map(el => elementToSvgTag(el, minX, minY))
    .filter(Boolean)
    .join('\n  ');

  return `<?xml version="1.0" encoding="UTF-8"?>
<svg viewBox="0 0 ${width} ${height}" width="${width}" height="${height}"
  xmlns="http://www.w3.org/2000/svg"
  version="1.1">
  <defs>
    <style>
      @import url('https://fonts.googleapis.com/css2?family=Caveat:wght@500;700&amp;family=Inter:wght@400;500;600;700&amp;display=swap');
    </style>
  </defs>
  ${bgRect}
  ${elementsSvg}
</svg>`;
}

// Triggers a browser download of the scene rendered as an SVG file.
export function downloadSvg(elements, options = {}, filename = 'drawing.svg') {
  const svgString = exportToSvgString(elements, options);
  const blob = new Blob([svgString], { type: 'image/svg+xml;charset=utf-8' });
  const url = URL.createObjectURL(blob);

  const downloadLink = document.createElement('a');
  downloadLink.download = filename.endsWith('.svg') ? filename : `${filename}.svg`;
  downloadLink.href = url;
  document.body.appendChild(downloadLink);
  downloadLink.click();
  document.body.removeChild(downloadLink);

  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
