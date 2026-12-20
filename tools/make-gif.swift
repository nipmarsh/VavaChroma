// Animated GIF from screenshots, with macOS's own image tools (no extra software).
// Each picture is scaled to WIDTH x HEIGHT (letterboxed on a dark background), shown for SECONDS,
// and the GIF loops forever.
// usage: swift tools/make-gif.swift OUT.gif WIDTH HEIGHT SECONDS IMG1.png IMG2.png ...
import Foundation
import ImageIO
import CoreGraphics
import UniformTypeIdentifiers

let a = CommandLine.arguments
guard a.count > 5, let w = Int(a[2]), let h = Int(a[3]), let secs = Double(a[4]) else {
    print("usage: swift make-gif.swift OUT.gif WIDTH HEIGHT SECONDS IMG..."); exit(1)
}
let files = Array(a[5...])
let out = URL(fileURLWithPath: a[1]) as CFURL
guard let dest = CGImageDestinationCreateWithURL(out, UTType.gif.identifier as CFString, files.count, nil) else {
    print("cannot create \(a[1])"); exit(1)
}
CGImageDestinationSetProperties(dest, [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFLoopCount: 0]] as CFDictionary)
let frame = [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFDelayTime: secs, kCGImagePropertyGIFUnclampedDelayTime: secs]] as CFDictionary
let space = CGColorSpace(name: CGColorSpace.sRGB)!
for f in files {
    guard let src = CGImageSourceCreateWithURL(URL(fileURLWithPath: f) as CFURL, nil),
          let img = CGImageSourceCreateImageAtIndex(src, 0, nil) else { print("cannot read \(f)"); exit(1) }
    let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    ctx.setFillColor(CGColor(srgbRed: 0.09, green: 0.09, blue: 0.10, alpha: 1))
    ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
    ctx.interpolationQuality = .high
    let s = min(Double(w) / Double(img.width), Double(h) / Double(img.height))
    let dw = Double(img.width) * s, dh = Double(img.height) * s
    ctx.draw(img, in: CGRect(x: (Double(w) - dw) / 2, y: (Double(h) - dh) / 2, width: dw, height: dh))
    CGImageDestinationAddImage(dest, ctx.makeImage()!, frame)
}
if !CGImageDestinationFinalize(dest) { print("writing failed"); exit(1) }
print("wrote \(a[1]): \(files.count) frames, \(w)x\(h), \(secs) s each")
