// Renders one PNG per second ("00:12 / 01:00" on a black box) for the burnt-in time of the test clips.
// ffmpeg here has no drawtext, so make-test-media.sh overlays these. Usage: swift timecode.swift OUTDIR SECONDS
import AppKit
let a = CommandLine.arguments
let dir = a[1], total = Int(a[2])!
try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
let W = 480, H = 100
func fmt(_ s: Int) -> String { String(format: "%02d:%02d", s / 60, s % 60) }
for s in 0...total {
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: W, pixelsHigh: H, bitsPerSample: 8, samplesPerPixel: 4,
        hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
    NSColor.black.setFill(); NSRect(x: 0, y: 0, width: W, height: H).fill()
    let attrs: [NSAttributedString.Key: Any] = [.font: NSFont.monospacedDigitSystemFont(ofSize: 64, weight: .bold), .foregroundColor: NSColor.white]
    NSString(string: "\(fmt(s)) / \(fmt(total))").draw(at: NSPoint(x: 16, y: 14), withAttributes: attrs)
    NSGraphicsContext.restoreGraphicsState()
    try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: String(format: "%@/tc%03d.png", dir, s)))
}
