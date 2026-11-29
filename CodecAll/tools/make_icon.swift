// Draws the CodecAll app icon: an analog voice wave turning into digital
// frames. Usage: swiftc -O -o /tmp/make_icon make_icon.swift && /tmp/make_icon
//   ../CodecAll/Assets.xcassets/AppIcon.appiconset
import AppKit

func draw(_ px: Int) -> Data {
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: px, pixelsHigh: px, bitsPerSample: 8,
                               samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB,
                               bytesPerRow: 0, bitsPerPixel: 0)!
    let g = NSGraphicsContext(bitmapImageRep: rep)!
    NSGraphicsContext.current = g
    let c = g.cgContext
    let k = CGFloat(px) / 1024
    c.scaleBy(x: k, y: k)
    // macOS icon grid: 824 pt tile centred in 1024, corner radius ~185.
    let tile = CGRect(x: 100, y: 100, width: 824, height: 824)
    let path = CGPath(roundedRect: tile, cornerWidth: 185, cornerHeight: 185, transform: nil)
    c.saveGState()
    c.setShadow(offset: CGSize(width: 0, height: -10), blur: 24, color: NSColor.black.withAlphaComponent(0.35).cgColor)
    c.addPath(path); c.setFillColor(NSColor.black.cgColor); c.fillPath()
    c.restoreGState()
    c.saveGState()
    c.addPath(path); c.clip()
    let grad = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: [
        NSColor(srgbRed: 0.09, green: 0.15, blue: 0.42, alpha: 1).cgColor,
        NSColor(srgbRed: 0.05, green: 0.47, blue: 0.53, alpha: 1).cgColor] as CFArray, locations: [0, 1])!
    c.drawLinearGradient(grad, start: CGPoint(x: 0, y: 924), end: CGPoint(x: 0, y: 100), options: [])
    // Soft highlight at the top.
    let hl = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: [
        NSColor.white.withAlphaComponent(0.16).cgColor, NSColor.white.withAlphaComponent(0).cgColor] as CFArray, locations: [0, 1])!
    c.drawLinearGradient(hl, start: CGPoint(x: 0, y: 924), end: CGPoint(x: 0, y: 600), options: [])

    let mid: CGFloat = 512, x0: CGFloat = 200, xs: CGFloat = 500, x1: CGFloat = 830
    // Analog part: 2.5 cycles of a wave growing to the centre, ending on
    // the centre line, as a smooth white stroke.
    func wave(_ x: CGFloat) -> CGFloat {
        let t = (x - x0) / (xs - x0)
        return mid + 190 * (0.35 + 0.65 * t) * sin(t * 2 * .pi * 2.5)
    }
    let line = CGMutablePath()
    line.move(to: CGPoint(x: x0, y: wave(x0)))
    var x = x0
    while x <= xs { line.addLine(to: CGPoint(x: x, y: wave(x))); x += 2 }
    c.addPath(line)
    c.setStrokeColor(NSColor.white.cgColor)
    c.setLineWidth(px <= 32 ? 50 : 34)
    c.setLineCap(.round); c.setLineJoin(.round)
    c.strokePath()
    // Digital part: frame bars about the centre line.
    let heights: [CGFloat] = px <= 32 ? [0.9, 0.55, 0.75, 0.35] : [0.95, 0.6, 0.8, 0.45, 0.7, 0.4, 0.25]
    let step = (x1 - xs - 30) / CGFloat(heights.count)
    let w = step * 0.6
    c.setFillColor(NSColor(srgbRed: 1.0, green: 0.72, blue: 0.24, alpha: 1).cgColor)
    for (i, hf) in heights.enumerated() {
        let cx = xs + 30 + step * (CGFloat(i) + 0.5)
        let h = 2 * 200 * hf
        let r = CGRect(x: cx - w / 2, y: mid - h / 2, width: w, height: h)
        c.addPath(CGPath(roundedRect: r, cornerWidth: w / 2, cornerHeight: w / 2, transform: nil))
        c.fillPath()
    }
    c.restoreGState()
    NSGraphicsContext.current = nil
    return rep.representation(using: .png, properties: [:])!
}

let out = CommandLine.arguments[1]
for (pt, scale) in [(16, 1), (16, 2), (32, 1), (32, 2), (128, 1), (128, 2), (256, 1), (256, 2), (512, 1), (512, 2)] {
    let name = "icon_\(pt)x\(pt)\(scale == 2 ? "@2x" : "").png"
    try! draw(pt * scale).write(to: URL(fileURLWithPath: out + "/" + name))
}
