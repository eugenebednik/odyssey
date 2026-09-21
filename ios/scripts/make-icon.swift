// Renders the Odyssey app icon (1024×1024, opaque) with CoreGraphics.
//   swift scripts/make-icon.swift Odyssey/Resources/Assets.xcassets/AppIcon.appiconset/AppIcon.png
// The mark is the product logo — an accent ring with a dot — on the Nocturne canvas, with the
// radar sweep and a ranging ring from the map. No raster sources; edit the numbers and re-run.
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

let size = 1024
let s = CGFloat(size)
let center = CGPoint(x: s / 2, y: s / 2)
let space = CGColorSpace(name: CGColorSpace.sRGB)!

func rgb(_ hex: UInt32, _ alpha: CGFloat = 1) -> CGColor {
    CGColor(colorSpace: space, components: [
        CGFloat((hex >> 16) & 0xFF) / 255, CGFloat((hex >> 8) & 0xFF) / 255, CGFloat(hex & 0xFF) / 255, alpha,
    ])!
}

let context = CGContext(
    data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0, space: space,
    bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
)!

// Canvas: #12141f fading to #0a0b14 at the corners.
context.setFillColor(rgb(0x0A0B14))
context.fill(CGRect(x: 0, y: 0, width: s, height: s))
let canvas = CGGradient(colorsSpace: space, colors: [rgb(0x161A2E), rgb(0x12141F), rgb(0x0A0B14)] as CFArray, locations: [0, 0.55, 1])!
context.drawRadialGradient(canvas, startCenter: center, startRadius: 0, endCenter: center, endRadius: s * 0.75, options: [.drawsAfterEndLocation])

// Indigo bloom.
let bloom = CGGradient(colorsSpace: space, colors: [rgb(0x262A60, 0.85), rgb(0x262A60, 0)] as CFArray, locations: [0, 1])!
context.drawRadialGradient(bloom, startCenter: center, startRadius: 0, endCenter: center, endRadius: s * 0.5, options: [])

// Faint map grid.
context.setLineWidth(2)
context.setStrokeColor(rgb(0x9184D9, 0.07))
for offset in stride(from: CGFloat(64), to: s, by: 128) {
    context.move(to: CGPoint(x: offset, y: 0)); context.addLine(to: CGPoint(x: offset, y: s))
    context.move(to: CGPoint(x: 0, y: offset)); context.addLine(to: CGPoint(x: s, y: offset))
}
context.strokePath()

// Radar sweep: a conic wedge built from thin slices, brightest at its leading edge.
let sweepRadius = s * 0.43
let slices = 160
let sweepStart = CGFloat.pi * 0.62, sweepSpan = CGFloat.pi * 0.62
for index in 0..<slices {
    let t = CGFloat(index) / CGFloat(slices)
    let a0 = sweepStart - t * sweepSpan
    let a1 = a0 - sweepSpan / CGFloat(slices) - 0.002
    context.setFillColor(rgb(0x9184D9, 0.34 * pow(1 - t, 1.6)))
    context.move(to: center)
    context.addArc(center: center, radius: sweepRadius, startAngle: a0, endAngle: a1, clockwise: true)
    context.closePath()
    context.fillPath()
}

// Ranging ring.
context.setStrokeColor(rgb(0x9184D9, 0.28))
context.setLineWidth(3)
context.strokeEllipse(in: CGRect(x: center.x - sweepRadius, y: center.y - sweepRadius, width: sweepRadius * 2, height: sweepRadius * 2))

// A venue on the ring: accent-tinted pin dot with a dashed route back to the centre.
let pinAngle = CGFloat.pi * 0.27
let pin = CGPoint(x: center.x + cos(pinAngle) * sweepRadius, y: center.y + sin(pinAngle) * sweepRadius)
context.saveGState()
context.setStrokeColor(rgb(0x9184D9, 0.75))
context.setLineWidth(6)
context.setLineCap(.round)
context.setLineDash(phase: 0, lengths: [18, 22])
context.move(to: center); context.addLine(to: pin)
context.strokePath()
context.restoreGState()
context.saveGState()
context.setShadow(offset: .zero, blur: 40, color: rgb(0xD2CEFD, 0.9))
context.setFillColor(rgb(0xD2CEFD))
context.fillEllipse(in: CGRect(x: pin.x - 26, y: pin.y - 26, width: 52, height: 52))
context.restoreGState()

// The mark: disc to clear the route behind it, glowing accent ring, solid dot.
let ringRadius = s * 0.205
context.setFillColor(rgb(0x12141F))
context.fillEllipse(in: CGRect(x: center.x - ringRadius - 34, y: center.y - ringRadius - 34, width: (ringRadius + 34) * 2, height: (ringRadius + 34) * 2))
for (blur, alpha) in [(CGFloat(90), CGFloat(0.55)), (36, 0.8)] {
    context.saveGState()
    context.setShadow(offset: .zero, blur: blur, color: rgb(0x9184D9, alpha))
    context.setStrokeColor(rgb(0x9184D9))
    context.setLineWidth(40)
    context.strokeEllipse(in: CGRect(x: center.x - ringRadius, y: center.y - ringRadius, width: ringRadius * 2, height: ringRadius * 2))
    context.restoreGState()
}
let dotRadius = s * 0.088
context.saveGState()
context.setShadow(offset: .zero, blur: 50, color: rgb(0x9184D9, 0.9))
let dot = CGGradient(colorsSpace: space, colors: [rgb(0xB5ABFC), rgb(0x9184D9)] as CFArray, locations: [0, 1])!
context.addEllipse(in: CGRect(x: center.x - dotRadius, y: center.y - dotRadius, width: dotRadius * 2, height: dotRadius * 2))
context.setFillColor(rgb(0x9184D9))
context.fillPath()
context.restoreGState()
context.saveGState()
context.addEllipse(in: CGRect(x: center.x - dotRadius, y: center.y - dotRadius, width: dotRadius * 2, height: dotRadius * 2))
context.clip()
context.drawRadialGradient(dot, startCenter: CGPoint(x: center.x - 20, y: center.y + 24), startRadius: 0, endCenter: center, endRadius: dotRadius * 1.1, options: [])
context.restoreGState()

// Vignette.
let vignette = CGGradient(colorsSpace: space, colors: [rgb(0x0A0B14, 0), rgb(0x0A0B14, 0.7)] as CFArray, locations: [0.55, 1])!
context.drawRadialGradient(vignette, startCenter: center, startRadius: 0, endCenter: center, endRadius: s * 0.74, options: [.drawsAfterEndLocation])

let output = URL(fileURLWithPath: CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : "AppIcon.png")
let destination = CGImageDestinationCreateWithURL(output as CFURL, UTType.png.identifier as CFString, 1, nil)!
CGImageDestinationAddImage(destination, context.makeImage()!, nil)
guard CGImageDestinationFinalize(destination) else { fatalError("could not write \(output.path)") }
print("wrote \(output.path)")
