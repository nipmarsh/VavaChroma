// Prism boot animation (bootanimation.zip for our Android images, one per Android version: its subtitle names it), drawn from the approved design
// (Main.dc.html: 1280x720 canvas, here x 1.5 = 1920x1080) with macOS's own graphics, plus cjpeg for the frames:
//   part0 (once, 3.6 s): a rounded glass prism draws in at the centre, fills with colour from the bottom, a soft
//          glow of colour blooms behind it, then "PRISM" (Inter 300) sharpens in and the subtitle fades in.
//   part1 (loop, 3 s): the colours turn slowly inside the glass and the glow breathes, until Android has started.
// Frames are 720x744 JPEG (cjpeg, quality 95, full colour resolution, dithered) of the centre only, shown centred on a BG screen.
// (Deliberately not a beam split into straight rays on black: that is a famous album cover.)
// The font is Prism's own Inter (apps/Prism/res/font/inter.ttf, SIL OFL). The zip is stored
// (bootanimation reads stored zips only), desc.txt first.
// usage: swift tools/make-prism-bootanim.swift ANDROID [OUT_ZIP]      (ANDROID: 13, 16...; a few minutes: 198 frames, then the zip)
//        swift tools/make-prism-bootanim.swift ANDROID --preview DIR   (five stills, to look at)
//        default OUT_ZIP: tools/aosp/device/chroma/prebuilt/bootanimation-prism-ANDROID.zip (chroma_tv_arm.mk picks it)
import Foundation
import CoreGraphics
import CoreText
import ImageIO
import UniformTypeIdentifiers

let W = 720, H = 744, FPS = 30                     // frames: only the centre (design x 400..880, y 60..556)
let OX: CGFloat = 400, OY: CGFloat = 60            // that area's top left (design px); bootanimation centres the
                                                   // frames on the screen and fills the rest with BG
let S: CGFloat = 1.5                               // design px -> output px
let INTRO = 3.6                                    // part0 length (s)
let LOOP = 3.0                                     // part1 length (s): one full turn of the colours
let PART0_FRAMES = Int(INTRO * Double(FPS))        // 108
let PART1_FRAMES = Int(LOOP * Double(FPS))         // 90
let BG = "#050507"
// The JPEGs are made by cjpeg (brew install jpeg-turbo) with colour at full resolution: macOS's own encoder halves it below
// quality 1.0 (blocky glow, rough edges on the projector) and at 1.0 makes 5 times bigger files (53 MB).
let CJPEG = ["/opt/homebrew/bin/cjpeg", "/usr/local/bin/cjpeg"].first { FileManager.default.isExecutableFile(atPath: $0) }

let here = URL(fileURLWithPath: #filePath).deletingLastPathComponent()      // tools/
let fontURL = here.appendingPathComponent("aosp/device/chroma/apps/Prism/res/font/inter.ttf")
guard CommandLine.arguments.count > 1, let androidVersion = Int(CommandLine.arguments[1]) else {
    print("usage: swift tools/make-prism-bootanim.swift ANDROID [OUT_ZIP | --preview DIR]   (ANDROID: 13, 16...)"); exit(2)
}
let args = Array(CommandLine.arguments.dropFirst(2))
let outZip = !args.isEmpty && args[0] != "--preview" ? URL(fileURLWithPath: args[0])
    : here.appendingPathComponent("aosp/device/chroma/prebuilt/bootanimation-prism-\(androidVersion).zip")

// ---- progress bar: one line, redrawn in place, as wide as the terminal ----------------------------------
func columns() -> Int {
    let p = Process()
    p.executableURL = URL(fileURLWithPath: "/usr/bin/tput")
    p.arguments = ["cols"]
    let pipe = Pipe()
    p.standardOutput = pipe
    p.standardError = FileHandle.nullDevice
    try? p.run()
    p.waitUntilExit()
    let s = String(data: pipe.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
    return Int(s.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 80
}
func bar(_ done: Int, _ total: Int, _ label: String) {
    let pct = total == 0 ? 100 : done * 100 / total
    let tail = " \(pct)%  \(done) / \(total) \(label)"
    let width = max(10, columns() - tail.count - 3)
    let fill = width * done / max(1, total)
    let line = "[" + String(repeating: "#", count: fill) + String(repeating: ".", count: width - fill) + "]" + tail
    FileHandle.standardOutput.write(("\r\u{1B}[K" + line).data(using: .utf8)!)
}

// ---- timing: CSS keyframe intervals with their cubic-bezier easing ---------------------------------------
func bezier(_ x1: Double, _ y1: Double, _ x2: Double, _ y2: Double, _ x: Double) -> Double {
    if x <= 0 { return 0 }
    if x >= 1 { return 1 }
    func b(_ t: Double, _ a: Double, _ c: Double) -> Double { 3 * a * t * (1 - t) * (1 - t) + 3 * c * t * t * (1 - t) + t * t * t }
    var lo = 0.0, hi = 1.0, t = x
    for _ in 0..<40 {                               // solve b(t, x1, x2) = x
        t = (lo + hi) / 2
        if b(t, x1, x2) < x { lo = t } else { hi = t }
    }
    return b(t, y1, y2)
}
/// Value of a keyframe track at cycle fraction p: keys (fraction, value); easing applied per interval.
func track(_ p: Double, _ keys: [(Double, Double)], _ e: (Double, Double, Double, Double)) -> Double {
    if p <= keys[0].0 { return keys[0].1 }
    for i in 1..<keys.count where p <= keys[i].0 {
        let (a, va) = keys[i - 1], (b, vb) = keys[i]
        let f = b > a ? bezier(e.0, e.1, e.2, e.3, (p - a) / (b - a)) : 1
        return va + (vb - va) * f
    }
    return keys[keys.count - 1].1
}
let EASE_BEAM = (0.4, 0.0, 0.2, 1.0), EASE_SOFT = (0.2, 0.8, 0.2, 1.0), EASE = (0.25, 0.1, 0.25, 1.0)
let EASE_IN_OUT = (0.42, 0.0, 0.58, 1.0)

// ---- colours and font ------------------------------------------------------------------------------------
func rgb(_ hex: String, _ a: CGFloat = 1) -> CGColor {
    let v = Int(hex.dropFirst(), radix: 16)!
    return CGColor(srgbRed: CGFloat((v >> 16) & 255) / 255, green: CGFloat((v >> 8) & 255) / 255,
                   blue: CGFloat(v & 255) / 255, alpha: a)
}
guard let descs = CTFontManagerCreateFontDescriptorsFromURL(fontURL as CFURL) as? [CTFontDescriptor], let base = descs.first else {
    print("cannot read \(fontURL.path)"); exit(1)
}
func inter(_ sizePx: CGFloat, weight: Double, opsz: Double) -> CTFont {
    var d = CTFontDescriptorCreateCopyWithVariation(base, NSNumber(value: 0x77676874), CGFloat(weight))    // 'wght'
    d = CTFontDescriptorCreateCopyWithVariation(d, NSNumber(value: 0x6F70737A), CGFloat(opsz))            // 'opsz'
    return CTFontCreateWithFontDescriptor(d, sizePx, nil)
}
let wordFont = inter(44 * S, weight: 300, opsz: 32)     // CSS optical sizing: opsz = size, Inter's range 14..32
let subFont = inter(15 * S, weight: 400, opsz: 15)

/// A line of text with CSS letter-spacing (added after every letter, the last one too, as browsers do).
func line(_ s: String, _ font: CTFont, _ spacing: CGFloat, _ color: CGColor) -> (CTLine, CGFloat) {
    let attrs: [NSAttributedString.Key: Any] = [
        NSAttributedString.Key(kCTFontAttributeName as String): font,
        NSAttributedString.Key(kCTForegroundColorAttributeName as String): color,
        NSAttributedString.Key(kCTKernAttributeName as String): spacing,
    ]
    let l = CTLineCreateWithAttributedString(NSAttributedString(string: s, attributes: attrs))
    return (l, CGFloat(CTLineGetTypographicBounds(l, nil, nil, nil)))
}

// ---- one frame --------------------------------------------------------------------------------------------
let space = CGColorSpace(name: CGColorSpace.sRGB)!
let HUES = ["#FF5A5F", "#FFB340", "#FFE66D", "#4CD97B", "#3D8BFF", "#A66CFF"]
let CX: CGFloat = 640, CY: CGFloat = 300          // the mark's centre (design px)

/// The mark: an upright triangle with rounded corners, centred on CX, CY.
func markPath() -> CGPath {
    let side: CGFloat = 170, h = side * 0.8660254, r: CGFloat = 18
    let top = CGPoint(x: CX, y: CY - h * 2 / 3), br = CGPoint(x: CX + side / 2, y: CY + h / 3)
    let bl = CGPoint(x: CX - side / 2, y: CY + h / 3)
    let p = CGMutablePath()
    p.move(to: CGPoint(x: (top.x + bl.x) / 2, y: (top.y + bl.y) / 2))
    p.addArc(tangent1End: top, tangent2End: br, radius: r)
    p.addArc(tangent1End: br, tangent2End: bl, radius: r)
    p.addArc(tangent1End: bl, tangent2End: top, radius: r)
    p.closeSubpath()
    return p
}
let MARK = markPath()
let MARK_TOP = CY - 170 * 0.8660254 * 2 / 3, MARK_BOTTOM = CY + 170 * 0.8660254 / 3

/// 0..1 inside [a, b] seconds, eased.
func span(_ t: Double, _ a: Double, _ b: Double, _ e: (Double, Double, Double, Double) = EASE_SOFT) -> Double {
    track(t, [(a, 0), (b, 1)], e)
}

/// The colour angle: one slow turn every LOOP seconds, from the moment colour appears (continuous across parts).
func hueAngle(_ t: Double) -> CGFloat { CGFloat(2 * Double.pi * (t - 0.7) / LOOP) }

/// Draws the scene at time t seconds since the animation started (part1 continues the same clock).
func frame(_ t: Double) -> CGImage {
    // 16 bits per colour, brought down to 8 with a fine dither at the end: in 8 bits the dark glow shows bands
    let ctx = CGContext(data: nil, width: W, height: H, bitsPerComponent: 16, bytesPerRow: W * 8, space: space,
                        bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue | CGBitmapInfo.byteOrder16Little.rawValue)!
    ctx.setFillColor(rgb(BG))
    ctx.fill(CGRect(x: 0, y: 0, width: W, height: H))
    ctx.translateBy(x: 0, y: CGFloat(H))           // design coordinates: y down, x 1.5
    ctx.scaleBy(x: S, y: -S)
    ctx.translateBy(x: -OX, y: -OY)
    let th = hueAngle(t)

    // glow behind the mark: six soft colour lights circling slowly, blooming in, then breathing gently
    let bloom = span(t, 1.4, 2.5) * (1 + 0.18 * sin(2 * Double.pi * (t - 2.5) / LOOP))
    if bloom > 0 {
        for (i, c) in HUES.enumerated() {
            let a = th + CGFloat(i) * .pi / 3
            let at = CGPoint(x: CX + 46 * cos(a), y: CY + 46 * sin(a))
            let g = CGGradient(colorsSpace: space, colors: [rgb(c, CGFloat(0.30 * bloom)), rgb(c, 0)] as CFArray,
                               locations: [0, 1])!
            ctx.drawRadialGradient(g, startCenter: at, startRadius: 0, endCenter: at, endRadius: 190, options: [])
        }
    }

    // the glass: fades and scales in while its edge is drawn round
    let ga = span(t, 0.2, 0.9)
    let sc = CGFloat(0.9 + 0.1 * span(t, 0.0, 1.0))
    ctx.saveGState()
    ctx.translateBy(x: CX, y: CY)
    ctx.scaleBy(x: sc, y: sc)
    ctx.translateBy(x: -CX, y: -CY)
    if ga > 0 {
        ctx.saveGState()
        ctx.addPath(MARK)
        ctx.clip()
        ctx.setFillColor(rgb("#16161C", CGFloat(0.85 * ga)))
        ctx.fill(CGRect(x: 0, y: 0, width: 1280, height: 720))
        // colour rises inside the glass, its direction turning slowly
        let level = span(t, 0.7, 1.9)
        if level > 0 {
            let y0 = MARK_BOTTOM - (MARK_BOTTOM - MARK_TOP + 4) * CGFloat(level)
            ctx.clip(to: CGRect(x: 0, y: y0, width: 1280, height: 720 - y0))
            var cols = HUES.map { rgb($0, 0.9) }
            cols.append(rgb(HUES[0], 0.9))
            let locs: [CGFloat] = (0...6).map { CGFloat($0) / 6 }
            let g = CGGradient(colorsSpace: space, colors: cols as CFArray, locations: locs)!
            let d: CGFloat = 110
            ctx.drawLinearGradient(g, start: CGPoint(x: CX - d * cos(th), y: CY - d * sin(th)),
                                   end: CGPoint(x: CX + d * cos(th), y: CY + d * sin(th)),
                                   options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
        }
        ctx.restoreGState()
        // glass sheen on top
        ctx.saveGState()
        ctx.addPath(MARK)
        ctx.clip()
        let sheen = CGGradient(colorsSpace: space, colors: [rgb("#FFFFFF", CGFloat(0.28 * ga)), rgb("#FFFFFF", 0)] as CFArray,
                               locations: [0, 1])!
        ctx.drawLinearGradient(sheen, start: CGPoint(x: CX - 60, y: MARK_TOP), end: CGPoint(x: CX + 10, y: CY + 20), options: [])
        ctx.restoreGState()
    }
    // the edge, drawn round from the top
    let edge = span(t, 0.0, 0.9, EASE_BEAM)
    if edge > 0 {
        ctx.addPath(MARK)
        ctx.setStrokeColor(rgb("#FFFFFF", 0.75))
        ctx.setLineWidth(1.6)
        ctx.setLineJoin(.round)
        ctx.setLineCap(.round)
        ctx.setLineDash(phase: 0, lengths: [CGFloat(edge) * 520 + 0.01, 2000])
        ctx.strokePath()
        ctx.setLineDash(phase: 0, lengths: [])
    }
    ctx.restoreGState()

    // "PRISM": letter-spacing .42em -> .18em, blur 6 -> 0, fades in
    let wa = span(t, 2.0, 2.8)
    if wa > 0 {
        let em = 0.42 - 0.24 * wa
        let blur = 6 * (1 - wa)
        text(ctx, "PRISM", wordFont, CGFloat(em) * 44 * S, baseline: 452 + 0.96875 * 44,
             color: rgb("#F5F5F7", CGFloat(wa)), blur: CGFloat(blur))
    }
    // subtitle 14 px under the word's line box (Inter's line height 1.2109 em)
    let sa = 0.55 * span(t, 2.6, 3.3, EASE)
    if sa > 0 {
        text(ctx, "Android TV \(androidVersion) for VAVA Chroma", subFont, 0.08 * 15 * S,
             baseline: 452 + 1.2109 * 44 + 14 + 0.96875 * 15, color: rgb("#C7C7CC", CGFloat(sa)), blur: 0)
    }
    return dithered(ctx)
}

/// One fixed noise value per pixel and colour, -0.5..0.5 of an 8-bit step (fixed: nothing flickers between frames).
let NOISE: [Float] = {
    var x: UInt32 = 0x9E3779B9
    return (0..<(W * H * 3)).map { _ in x ^= x << 13; x ^= x >> 17; x ^= x << 5; return Float(x) / Float(UInt32.max) - 0.5 }
}()

/// The 16-bit drawing as an 8-bit picture, dithered. The flat BG stays exact (it must match the screen around it).
func dithered(_ ctx: CGContext) -> CGImage {
    let src = ctx.data!.bindMemory(to: UInt16.self, capacity: W * H * 4)
    let out = CGContext(data: nil, width: W, height: H, bitsPerComponent: 8, bytesPerRow: W * 4, space: space,
                        bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    let dst = out.data!.bindMemory(to: UInt8.self, capacity: W * H * 4)
    for i in 0..<(W * H) {
        for c in 0..<3 {
            let v = Float(src[i * 4 + c]) / 257
            let whole = v.rounded()
            let n = abs(v - whole) < 0.02 ? whole : (v + NOISE[i * 3 + c]).rounded()
            dst[i * 4 + c] = UInt8(max(0, min(255, n)))
        }
        dst[i * 4 + 3] = 255
    }
    return out.makeImage()!
}

/// A line from a to b of which only the first `len` design px are drawn (an SVG dash revealing it).
func drawGrowing(_ ctx: CGContext, _ a: CGPoint, _ b: CGPoint, _ len: Double, _ color: CGColor, _ width: CGFloat) {
    let full = hypot(Double(b.x - a.x), Double(b.y - a.y))
    let f = CGFloat(min(1, len / full))
    if f <= 0 || color.alpha <= 0 { return }
    ctx.setStrokeColor(color)
    ctx.setLineWidth(width)
    ctx.move(to: a)
    ctx.addLine(to: CGPoint(x: a.x + (b.x - a.x) * f, y: a.y + (b.y - a.y) * f))
    ctx.strokePath()
}

/// Centred text (its box includes the trailing letter-spacing, as CSS); blur = CSS blur radius in design px.
func text(_ ctx: CGContext, _ s: String, _ font: CTFont, _ spacingPx: CGFloat, baseline: CGFloat, color: CGColor, blur: CGFloat) {
    let (l, w) = line(s, font, spacingPx, blur > 0.05 ? rgb("#000000", 1) : color)
    ctx.saveGState()
    ctx.scaleBy(x: 1 / S, y: -1 / S)               // back to output px, y up, for CoreText
    let x = 640 * S - w / 2                         // centred on the design's middle
    let y = -baseline * S
    if blur > 0.05 {
        // blurred only: draw the text far off the frame and let its shadow fall in place
        let away: CGFloat = 4000
        ctx.setShadow(offset: CGSize(width: 0, height: -away), blur: blur * S * 2, color: color)
        ctx.textPosition = CGPoint(x: x, y: y + away)
    } else {
        ctx.textPosition = CGPoint(x: x, y: y)
    }
    CTLineDraw(l, ctx)
    ctx.restoreGState()
}

/// JPEG frames: the soft glow makes PNGs huge (70 MB), JPEG keeps the zip small; bootanimation decodes both.
func writePNG(_ img: CGImage, _ url: URL) {
    if url.pathExtension == "jpg" { writeJPEG(img, url); return }
    let d = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil)!
    CGImageDestinationAddImage(d, img, nil)
    if !CGImageDestinationFinalize(d) { print("\ncannot write \(url.path)"); exit(1) }
}
func writeJPEG(_ img: CGImage, _ url: URL) {
    guard let cjpeg = CJPEG else { print("\ncjpeg is missing: brew install jpeg-turbo"); exit(1) }
    let px = img.dataProvider!.data! as Data
    var ppm = Data("P6\n\(W) \(H)\n255\n".utf8)
    ppm.reserveCapacity(ppm.count + W * H * 3)
    px.withUnsafeBytes { (b: UnsafeRawBufferPointer) in
        var rgb = [UInt8](repeating: 0, count: W * H * 3)
        for i in 0..<(W * H) { for c in 0..<3 { rgb[i * 3 + c] = b[i * 4 + c] } }
        ppm.append(contentsOf: rgb)
    }
    let tmp = url.deletingPathExtension().appendingPathExtension("ppm")
    try! ppm.write(to: tmp)
    let p = Process()
    p.executableURL = URL(fileURLWithPath: cjpeg)
    p.arguments = ["-quality", "95", "-sample", "1x1", "-optimize", "-outfile", url.path, tmp.path]
    try! p.run()
    p.waitUntilExit()
    try? FileManager.default.removeItem(at: tmp)
    if p.terminationStatus != 0 { print("\ncannot write \(url.path)"); exit(1) }
}

// ---- frames, desc.txt, stored zip ----------------------------------------------------------------------
let fm = FileManager.default
if args.count > 1 && args[0] == "--preview" {        // a few stills to look at
    let dir = URL(fileURLWithPath: args[1])
    try! fm.createDirectory(at: dir, withIntermediateDirectories: true)
    for (name, t) in [("a-edge", 0.6), ("b-fill", 1.4), ("c-glow", 2.3), ("d-word", 3.5), ("e-loop", 4.6)] {
        let f = frame(t)
        writePNG(f, dir.appendingPathComponent(name + ".png"))
        writePNG(f, dir.appendingPathComponent(name + ".jpg"))
    }
    exit(0)
}
let work = fm.temporaryDirectory.appendingPathComponent("prism-bootanim-\(getpid())")
try? fm.removeItem(at: work)
for part in ["part0", "part1"] { try! fm.createDirectory(at: work.appendingPathComponent(part), withIntermediateDirectories: true) }
let total = PART0_FRAMES + PART1_FRAMES
var done = 0
bar(0, total, "frames")
for i in 0..<PART0_FRAMES {
    writePNG(frame(Double(i) / Double(FPS)), work.appendingPathComponent(String(format: "part0/%03d.jpg", i)))
    done += 1
    bar(done, total, "frames")
}
for i in 0..<PART1_FRAMES {
    writePNG(frame(INTRO + Double(i) / Double(FPS)), work.appendingPathComponent(String(format: "part1/%03d.jpg", i)))
    done += 1
    bar(done, total, "frames")
}
try! "\(W) \(H) \(FPS)\nc 1 0 part0 \(BG)\np 0 0 part1 \(BG)\n".write(to: work.appendingPathComponent("desc.txt"),
                                                                         atomically: true, encoding: .ascii)
try? fm.removeItem(at: outZip)
try! fm.createDirectory(at: outZip.deletingLastPathComponent(), withIntermediateDirectories: true)
let zip = Process()
zip.executableURL = URL(fileURLWithPath: "/usr/bin/zip")
zip.currentDirectoryURL = work
zip.arguments = ["-0", "-X", "-D", "-q", "-r", outZip.path, "desc.txt", "part0", "part1"]    // -0: stored
try! zip.run()
zip.waitUntilExit()
try? fm.removeItem(at: work)
if zip.terminationStatus != 0 { print("\nzip failed"); exit(1) }
let size = (try? fm.attributesOfItem(atPath: outZip.path)[.size] as? Int) ?? 0
print("\n\(outZip.path)  \(total) frames, \(size / 1024) KB")
