// Prism Help animations: short silent looping MP4s, one above each Help answer (About > Help).
// Made from REAL adb screencaps of the Prism screens (tools/help-anims/shots/) plus the remote key to press, drawn
// in Prism's dark glass style with macOS's own graphics and video encoder (CoreGraphics + AVFoundation; no extra
// software). The clips hold no text: the answer under the clip stays translated.
//
//   swift tools/make-help-anims.swift mask            raw captures -> masked shots (privacy, see masks.json)
//   swift tools/make-help-anims.swift render [aN ...] storyboards.json + shots -> res/raw/help_aN.mp4, TODO.md
//   (tools/help-anims/render.sh runs both in a Terminal tab with the progress bar.)
//
// Storyboards (tools/help-anims/storyboards.json): per answer a list of steps; a step is one screencap ("shot"), the
// focus ring on it ("focus": {"text": label to find in the capture's uiautomator dump, "rect": [x,y,w,h] in the
// 1920x1080 capture as fallback}), how long it stays ("hold", s) and the remote key(s) pressed at its end ("key").
// Two steps on the same shot: the ring glides; another shot: cross-fade ("enter": "dip" fades through black:
// time passes, e.g. a third-party app was open). A step whose shot is not captured yet ends the clip there (it never
// jumps over a screen) and is listed in TODO.md. Steps without "shot" draw only the remote (answer 5: no screen).
//
// Privacy (tools/help-anims/masks.json): every shot has an entry, written after LOOKING at the capture: the
// rectangles to black out (Wi-Fi names other than ours, serials, MAC, IP, USB file names, photos of people) and a
// "reviewed" note. `mask` refuses a capture with no entry or an empty "reviewed": a new screen is never used unseen.
// Masks are filled with the colour around them, then the picture is scaled to 960x540 and saved in shots/.
import Foundation
import CoreGraphics
import ImageIO
import AVFoundation
import CoreVideo
import UniformTypeIdentifiers

let here = URL(fileURLWithPath: #filePath).deletingLastPathComponent()             // tools/
let dir = here.appendingPathComponent("help-anims")
let shotsDir = dir.appendingPathComponent("shots")
let rawOut = here.appendingPathComponent("aosp/device/chroma/apps/Prism/res/raw")
let CAP_W = 1920.0                                                                   // capture coordinates

// ---- progress bar: one line, redrawn in place, as wide as the terminal ---------------------------------------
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
var cols = columns()
func bar(_ done: Int, _ total: Int, _ label: String) {
    let pct = total == 0 ? 100 : done * 100 / total
    var tail = " \(pct)%  \(done) / \(total) frames  \(label)"
    if tail.count > cols - 14 { tail = String(tail.prefix(max(0, cols - 14))) }
    let width = max(8, min(50, cols - tail.count - 3))
    let fill = width * done / max(1, total)
    let line = "[" + String(repeating: "#", count: fill) + String(repeating: ".", count: width - fill) + "]" + tail
    FileHandle.standardOutput.write(("\r\u{1B}[K" + line).data(using: .utf8)!)
}
func fail(_ s: String) -> Never {
    FileHandle.standardError.write(("\nERROR: " + s + "\n").data(using: .utf8)!)
    exit(1)
}

// ---- storyboard and mask files ---------------------------------------------------------------------------------
struct Focus: Decodable { let text: String?; let rect: [Double]?; let radius: Double? }
struct Step: Decodable {
    let shot: String?
    let focus: Focus?
    let hold: Double
    let key: [String]?
    let key_hold: Bool?          // the key(s) stay pressed for the whole hold, with a progress ring (answer 5)
    let pulse: Bool?             // remote sends: signal arcs over the remote (answer 5)
    let enter: String?           // "dip": fade through black into this step
    let capture: String?         // for TODO.md: how capture.sh takes this shot
    let usb: Bool?               // projector scene: the USB stick slides in here and stays plugged (answer 10)
    let beam: Bool?              // projector scene: the projector lights its picture here (answer 10)
}
struct Answer: Decodable {
    let id: String               // a1..a10 = about_help_a1..a10; file res/raw/help_<id>.mp4
    let remote: String?          // where the remote sits: "left" (default), "left-mid" (screens with a bottom bar), "right", "center" (no screen), "none"
    let scene: String?           // "projector": a drawn projector instead of a screen; its POWER is the button on it
    let todo: String?            // why the answer has no clip yet (nothing capturable)
    let steps: [Step]
}
struct Board: Decodable {
    let size: [Int]; let fps: Int; let max_bytes: Int
    let fade: Double; let glide: Double; let dip: Double; let end_hold: Double
    let answers: [Answer]
}
struct MaskEntry: Decodable { let raw: String?; let masks: [[Double]]; let reviewed: String }
struct MaskFile: Decodable { let raw_dir: String; let shots: [String: MaskEntry] }

func load<T: Decodable>(_ t: T.Type, _ name: String) -> T {
    let url = dir.appendingPathComponent(name)
    guard let d = try? Data(contentsOf: url) else { fail("cannot read \(url.path)") }
    do { return try JSONDecoder().decode(t, from: d) } catch { fail("\(name): \(error)") }
}

// ---- pictures --------------------------------------------------------------------------------------------------
let srgb = CGColorSpace(name: CGColorSpace.sRGB)!
func readImage(_ url: URL) -> CGImage? {
    guard let s = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
    return CGImageSourceCreateImageAtIndex(s, 0, nil)
}
func writePNG(_ img: CGImage, _ url: URL) {
    guard let d = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil) else { fail("cannot write \(url.path)") }
    CGImageDestinationAddImage(d, img, nil)
    if !CGImageDestinationFinalize(d) { fail("cannot write \(url.path)") }
}
func bitmap(_ w: Int, _ h: Int) -> CGContext {
    CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: srgb,
              bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
}
func color(_ argb: UInt32, _ alpha: Double = 1) -> CGColor {
    let a = Double((argb >> 24) & 0xFF) / 255 * alpha
    return CGColor(srgbRed: Double((argb >> 16) & 0xFF) / 255, green: Double((argb >> 8) & 0xFF) / 255,
                   blue: Double(argb & 0xFF) / 255, alpha: a)
}
func mix(_ a: UInt32, _ b: UInt32, _ t: Double) -> CGColor {
    func c(_ v: UInt32, _ s: UInt32) -> Double { Double((v >> s) & 0xFF) / 255 }
    func m(_ s: UInt32) -> Double { c(a, s) + (c(b, s) - c(a, s)) * t }
    return CGColor(srgbRed: m(16), green: m(8), blue: m(0), alpha: m(24))
}
// Prism colours (Ui.java)
let BLUE: UInt32 = 0xFF3D8BFF, INK: UInt32 = 0xFFC7C7CC, INK_ON: UInt32 = 0xFFF5F5F7, GLASS: UInt32 = 0xE6121216
let EDGE: UInt32 = 0x1AFFFFFF, FILL: UInt32 = 0x14FFFFFF, SCREEN: UInt32 = 0xFF0A0A0D

// ---- mask: raw captures -> shots/ --------------------------------------------------------------------------------
/// Average colour of the 3 px band just outside r (clamped to the picture): what the masked area is filled with.
func around(_ data: UnsafePointer<UInt8>, _ bpr: Int, _ w: Int, _ h: Int, _ r: CGRect) -> CGColor {
    var s = [0.0, 0.0, 0.0], n = 0.0
    let x0 = max(0, Int(r.minX) - 3), x1 = min(w - 1, Int(r.maxX) + 3)
    let y0 = max(0, Int(r.minY) - 3), y1 = min(h - 1, Int(r.maxY) + 3)
    for y in y0...y1 {
        for x in x0...x1 where !(x >= Int(r.minX) && x < Int(r.maxX) && y >= Int(r.minY) && y < Int(r.maxY)) {
            let p = data + y * bpr + x * 4
            s[0] += Double(p[0]); s[1] += Double(p[1]); s[2] += Double(p[2]); n += 1
        }
    }
    if n == 0 { return color(SCREEN) }
    return CGColor(srgbRed: s[0] / n / 255, green: s[1] / n / 255, blue: s[2] / n / 255, alpha: 1)
}

/// The focusable view around each wanted label, from a uiautomator dump: label -> [x, y, w, h] (capture pixels).
final class DumpReader: NSObject, XMLParserDelegate {
    var stack: [(bounds: [Double], focusable: Bool)] = []
    var found: [String: [Double]] = [:]
    let wanted: Set<String>
    init(_ wanted: Set<String>) { self.wanted = wanted }
    static func bounds(_ s: String) -> [Double] {
        let n = s.split(whereSeparator: { !"0123456789".contains($0) }).compactMap { Double($0) }
        return n.count == 4 ? [n[0], n[1], n[2] - n[0], n[3] - n[1]] : []
    }
    func parser(_ p: XMLParser, didStartElement e: String, namespaceURI: String?, qualifiedName: String?, attributes a: [String: String]) {
        guard e == "node" else { return }
        let b = DumpReader.bounds(a["bounds"] ?? "")
        stack.append((b, a["focusable"] == "true"))
        let text = (a["text"] ?? "").trimmingCharacters(in: .whitespaces)
        if wanted.contains(text), found[text] == nil {
            let box = stack.reversed().first(where: { $0.focusable && $0.bounds.count == 4 })?.bounds ?? b
            if box.count == 4 { found[text] = box }
        }
    }
    func parser(_ p: XMLParser, didEndElement e: String, namespaceURI: String?, qualifiedName: String?) {
        if e == "node", !stack.isEmpty { stack.removeLast() }
    }
}

func maskAll(_ board: Board) {
    let mf = load(MaskFile.self, "masks.json")
    let rawDir = URL(fileURLWithPath: (mf.raw_dir as NSString).expandingTildeInPath)
    try? FileManager.default.createDirectory(at: shotsDir, withIntermediateDirectories: true)
    var wanted: [String: Set<String>] = [:]                     // shot -> labels the storyboards look for
    for a in board.answers { for s in a.steps { if let sh = s.shot, let t = s.focus?.text { wanted[sh, default: []].insert(t) } } }
    let raws = ((try? FileManager.default.contentsOfDirectory(atPath: rawDir.path)) ?? []).filter { $0.hasSuffix(".png") }.sorted()
    var done = 0, refused: [String] = []
    for name in raws {
        guard let e = mf.shots[name], !e.reviewed.trimmingCharacters(in: .whitespaces).isEmpty else {
            refused.append(name); continue
        }
        let src = rawDir.appendingPathComponent(e.raw ?? name)
        guard let img = readImage(src) else { fail("cannot read \(src.path)") }
        let w = img.width, h = img.height
        let ctx = bitmap(w, h)
        ctx.draw(img, in: CGRect(x: 0, y: 0, width: w, height: h))
        let k = Double(w) / CAP_W
        let data = ctx.data!.assumingMemoryBound(to: UInt8.self), bpr = ctx.bytesPerRow
        for m in e.masks where m.count == 4 {
            // masks are top-left based; the bitmap's memory is top row first too
            let r = CGRect(x: m[0] * k, y: m[1] * k, width: m[2] * k, height: m[3] * k)
            let fillColor = around(data, bpr, w, h, r)
            ctx.setFillColor(fillColor)
            ctx.fill(CGRect(x: r.minX, y: Double(h) - r.maxY, width: r.width, height: r.height))
        }
        let out = bitmap(board.size[0], board.size[1])
        out.interpolationQuality = .high
        out.draw(ctx.makeImage()!, in: CGRect(x: 0, y: 0, width: board.size[0], height: board.size[1]))
        writePNG(out.makeImage()!, shotsDir.appendingPathComponent(name))
        // focus rectangles from the capture's uiautomator dump (labels only: the dump itself stays outside the repo)
        let base = (name as NSString).deletingPathExtension
        let xml = rawDir.appendingPathComponent(base + ".xml")
        let rectsURL = shotsDir.appendingPathComponent(base + ".rects.json")
        if let want = wanted[name], FileManager.default.fileExists(atPath: xml.path), let p = XMLParser(contentsOf: xml) {
            let r = DumpReader(want)
            p.delegate = r
            p.parse()
            let d = try! JSONSerialization.data(withJSONObject: r.found, options: [.prettyPrinted, .sortedKeys])
            try! d.write(to: rectsURL)
        }
        done += 1
        print("masked \(name) (\(e.masks.count) area\(e.masks.count == 1 ? "" : "s"))")
    }
    print("\(done) shot(s) written to \(shotsDir.path)")
    if !refused.isEmpty {
        print("NOT USED (no reviewed entry in masks.json; look at each picture, then add its masks and a note):")
        for r in refused { print("  \(rawDir.path)/\(r)") }
    }
}

// ---- remote control drawing ------------------------------------------------------------------------------------
// The VAVA remote as in Prism's setup step "Connect Remote" (setup_remote_closeup, made by
// build/prism-setup/remote-options/make_remote_options.py, realistic()): graphite body with a lit edge and a sheen,
// dark round keys, the dark D-pad disc with OK, the volume rocker. Only its top is shown: from the volume rocker on,
// the remote fades out (setup shows a bit more; the clips need the room). Our own drawing (layout read from VAVA's pairing picture, nothing copied).
// Geometry in remote units: body 100 wide, origin at its top-left; the shown part is RB units tall.
let RB = 242.0, FADE_Y = 214.0                       // shown body bottom; the fade starts under Input and Menu
let REMOTE_H = RB / 100                              // shown height in units of the remote's width
let RBODY = 26.0
let KEYS: [String: (x: Double, y: Double, r: Double)] = [
    "POWER": (21, 33, 8.5), "MIC": (79, 33, 8.5),
    "BACK": (21, 162, 8.5), "ROUND": (79, 162, 8.5), "HOME": (50, 179, 10),
    "INPUT": (21, 198, 8.5), "MENU": (79, 198, 8.5),
]
let LED = (x: 50.0, y: 44.0)
let DPAD = (x: 50.0, y: 97.0, R: 40.0, r: 16.0)
let VOL = (x0: 10.0, y0: 223.0, x1: 90.0, y1: 244.0)

func circlePath(_ x: Double, _ y: Double, _ r: Double) -> CGPath {
    CGPath(ellipseIn: CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r), transform: nil)
}
/// Fills path with a linear gradient (stops: offset, ARGB) from p0 to p1; alpha scales every stop.
func fillLinear(_ c: CGContext, _ path: CGPath, _ p0: CGPoint, _ p1: CGPoint, _ stops: [(Double, UInt32)], _ alpha: Double = 1) {
    guard alpha > 0 else { return }
    let g = CGGradient(colorsSpace: srgb, colors: stops.map { color($0.1, alpha) } as CFArray, locations: stops.map { CGFloat($0.0) })!
    c.saveGState(); c.addPath(path); c.clip()
    c.drawLinearGradient(g, start: p0, end: p1, options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
    c.restoreGState()
}
func fillRadial(_ c: CGContext, _ path: CGPath, _ ctr: CGPoint, _ r: Double, _ stops: [(Double, UInt32)], _ alpha: Double = 1) {
    guard alpha > 0 else { return }
    let g = CGGradient(colorsSpace: srgb, colors: stops.map { color($0.1, alpha) } as CFArray, locations: stops.map { CGFloat($0.0) })!
    c.saveGState(); c.addPath(path); c.clip()
    c.drawRadialGradient(g, startCenter: ctr, startRadius: 0, endCenter: ctr, endRadius: r, options: [.drawsAfterEndLocation])
    c.restoreGState()
}

/// Draws the remote with its top-left at o, width u px (top-left based coordinates); it is REMOTE_H * u tall.
/// lit: key -> 0..1 (pressed: lit blue; UP/DOWN/LEFT/RIGHT light that quarter of the D-pad); ring: key -> 0..1 hold
/// progress (an arc round the key).
func drawRemote(_ c: CGContext, _ o: CGPoint, _ u: Double, lit: [String: Double], ring: [String: Double]) {
    let k = u / 100                                       // px per remote unit
    let minW = 1.0 / k                                    // 1 px, in units: thin lines never vanish
    func W(_ w: Double) -> Double { max(w, minW) }
    c.saveGState()
    c.translateBy(x: o.x, y: o.y)
    c.scaleBy(x: k, y: k)
    c.setLineCap(.round); c.setLineJoin(.round)
    // everything goes into one layer, then its lower part is faded out
    c.beginTransparencyLayer(in: CGRect(x: -40, y: -40, width: 180, height: RB + 80), auxiliaryInfo: nil)

    // body: top corners rounded, cut straight at RB (that part is faded)
    let body = CGMutablePath()
    body.move(to: CGPoint(x: 0, y: RB))
    body.addLine(to: CGPoint(x: 0, y: RBODY))
    body.addArc(tangent1End: CGPoint(x: 0, y: 0), tangent2End: CGPoint(x: RBODY, y: 0), radius: RBODY)
    body.addArc(tangent1End: CGPoint(x: 100, y: 0), tangent2End: CGPoint(x: 100, y: RBODY), radius: RBODY)
    body.addLine(to: CGPoint(x: 100, y: RB))
    body.closeSubpath()
    c.saveGState()                                        // soft shadow: keeps it apart from the screen behind
    c.setShadow(offset: CGSize(width: 0, height: u * 0.02), blur: u * 0.10, color: color(0xB3000000))
    c.addPath(body); c.setFillColor(color(0xFF2B2C31)); c.fillPath()
    c.restoreGState()
    // graphite: a lit left edge, a sheen, a darker right side; a highlight on top
    fillLinear(c, body, CGPoint(x: 0, y: 0), CGPoint(x: 100, y: 0),
               [(0, 0xFF34353A), (0.18, 0xFF2C2D32), (0.42, 0xFF36373D), (0.75, 0xFF24252A), (1, 0xFF1B1C20)])
    fillLinear(c, body, CGPoint(x: 50, y: 0), CGPoint(x: 50, y: 70), [(0, 0x24FFFFFF), (1, 0x00FFFFFF)])
    let edge = CGMutablePath()                            // the lit edge (sides and top; the bottom fades)
    edge.move(to: CGPoint(x: 0.4, y: RB))
    edge.addLine(to: CGPoint(x: 0.4, y: RBODY))
    edge.addArc(tangent1End: CGPoint(x: 0.4, y: 0.4), tangent2End: CGPoint(x: RBODY, y: 0.4), radius: RBODY - 0.4)
    edge.addArc(tangent1End: CGPoint(x: 99.6, y: 0.4), tangent2End: CGPoint(x: 99.6, y: RBODY), radius: RBODY - 0.4)
    edge.addLine(to: CGPoint(x: 99.6, y: RB))
    c.saveGState()
    c.addPath(edge); c.setLineWidth(W(0.8)); c.replacePathWithStrokedPath(); c.clip()
    let eg = CGGradient(colorsSpace: srgb, colors: [color(0x52FFFFFF), color(0x24FFFFFF)] as CFArray, locations: [0, 1])!
    c.drawLinearGradient(eg, start: CGPoint(x: 50, y: 0), end: CGPoint(x: 50, y: FADE_Y), options: [.drawsAfterEndLocation])
    c.restoreGState()

    // LED
    c.addPath(CGPath(roundedRect: CGRect(x: LED.x - 2.4, y: LED.y - 0.9, width: 4.8, height: 1.8), cornerWidth: 0.9, cornerHeight: 0.9, transform: nil))
    c.setFillColor(color(0xFF0B0B0D)); c.fillPath()

    func glow(_ x: Double, _ y: Double, _ r: Double, _ l: Double) {
        fillRadial(c, circlePath(x, y, r), CGPoint(x: x, y: y), r, [(0, 0x993D8BFF), (0.45, 0x993D8BFF), (1, 0x003D8BFF)], l)
    }
    func holdRing(_ x: Double, _ y: Double, _ r: Double, _ p: Double) {   // the hold timer round a key
        let rr = r + 3.6
        c.addPath(circlePath(x, y, rr)); c.setStrokeColor(color(0x33FFFFFF)); c.setLineWidth(W(1.4)); c.strokePath()
        if p > 0 {
            c.addArc(center: CGPoint(x: x, y: y), radius: rr, startAngle: -.pi / 2, endAngle: -.pi / 2 + 2 * .pi * min(1, p), clockwise: false)
            c.setStrokeColor(color(BLUE)); c.setLineWidth(W(1.8)); c.strokePath()
        }
    }

    // D-pad: lit rim, dark disc, the pressed quarter in blue, four small arrows, OK
    let cx = DPAD.x, cy = DPAD.y, R = DPAD.R, r = DPAD.r
    c.addPath(circlePath(cx, cy, R + 0.8)); c.setFillColor(color(0x59FFFFFF)); c.fillPath()
    fillRadial(c, circlePath(cx, cy, R), CGPoint(x: cx, y: cy - 8), R * 1.15, [(0, 0xFF1E1F23), (0.8, 0xFF121315), (1, 0xFF0C0C0E)])
    let dirs: [(String, Double)] = [("RIGHT", 0), ("DOWN", .pi / 2), ("LEFT", .pi), ("UP", 3 * .pi / 2)]
    for (name, ang) in dirs {
        let l = lit[name] ?? 0
        if l > 0 {
            let p = CGMutablePath()
            let ri = r + 1.6, ro = R - 0.6
            p.addArc(center: CGPoint(x: cx, y: cy), radius: ro, startAngle: ang - .pi / 4, endAngle: ang + .pi / 4, clockwise: false)
            p.addArc(center: CGPoint(x: cx, y: cy), radius: ri, startAngle: ang + .pi / 4, endAngle: ang - .pi / 4, clockwise: true)
            p.closeSubpath()
            c.saveGState()
            c.setShadow(offset: .zero, blur: u * 0.10 * l, color: color(BLUE, l))
            c.addPath(p); c.setFillColor(color(BLUE, l)); c.fillPath()
            c.restoreGState()
            fillLinear(c, p, CGPoint(x: cx + cos(ang) * ri, y: cy + sin(ang) * ri), CGPoint(x: cx + cos(ang) * ro, y: cy + sin(ang) * ro),
                       [(0, 0xFF2C6FE0), (1, 0xFF66A8FF)], l)
        }
        let tx = cx + cos(ang) * 30.5, ty = cy + sin(ang) * 30.5
        let bx = cx + cos(ang) * 28, by = cy + sin(ang) * 28
        let sx = -sin(ang) * 1.7, sy = cos(ang) * 1.7
        c.move(to: CGPoint(x: tx, y: ty)); c.addLine(to: CGPoint(x: bx + sx, y: by + sy)); c.addLine(to: CGPoint(x: bx - sx, y: by - sy))
        c.closePath()
        c.setFillColor(mix(0xFFD9D9DE, 0xFFFFFFFF, l)); c.fillPath()
    }
    let lok = lit["OK"] ?? 0
    if lok > 0 { glow(cx, cy, r * 1.7, lok) }
    c.addPath(circlePath(cx, cy, r + 0.8)); c.setFillColor(lok > 0 ? mix(0xFF08080A, 0xFF8FC0FF, lok) : color(0xFF08080A)); c.fillPath()
    fillRadial(c, circlePath(cx, cy, r), CGPoint(x: cx - 3, y: cy - 5), r * 1.4, [(0, 0xFF4A4B51), (0.55, 0xFF2E2F34), (1, 0xFF1D1E22)])
    fillLinear(c, circlePath(cx, cy, r), CGPoint(x: cx, y: cy - r), CGPoint(x: cx, y: cy + r), [(0, 0xFF66A8FF), (1, 0xFF2C6FE0)], lok)
    // the "OK" letters (the only text in the clips: it is printed on the key)
    let okp = CGMutablePath()
    okp.addEllipse(in: CGRect(x: cx - 0.28 * r - 0.2 * r, y: cy + 0.05 * r - 0.22 * r, width: 0.4 * r, height: 0.44 * r))
    okp.move(to: CGPoint(x: cx + 0.1 * r, y: cy - 0.32 * r)); okp.addLine(to: CGPoint(x: cx + 0.1 * r, y: cy + 0.27 * r))
    okp.move(to: CGPoint(x: cx + 0.42 * r, y: cy - 0.12 * r)); okp.addLine(to: CGPoint(x: cx + 0.12 * r, y: cy + 0.1 * r))
    okp.addLine(to: CGPoint(x: cx + 0.44 * r, y: cy + 0.27 * r))
    c.addPath(okp); c.setStrokeColor(mix(0xFFF2F2F5, 0xFFFFFFFF, lok)); c.setLineWidth(W(1.5)); c.strokePath()
    if let p = ring["OK"] { holdRing(cx, cy, r, p) }

    // volume rocker
    let vh = VOL.y1 - VOL.y0
    c.addPath(CGPath(roundedRect: CGRect(x: VOL.x0 - 0.6, y: VOL.y0 - 0.6, width: VOL.x1 - VOL.x0 + 1.2, height: vh + 1.2),
                     cornerWidth: vh / 2 + 0.6, cornerHeight: vh / 2 + 0.6, transform: nil))
    c.setFillColor(color(0x4DFFFFFF)); c.fillPath()
    fillLinear(c, CGPath(roundedRect: CGRect(x: VOL.x0, y: VOL.y0, width: VOL.x1 - VOL.x0, height: vh), cornerWidth: vh / 2, cornerHeight: vh / 2, transform: nil),
               CGPoint(x: 0, y: VOL.y0), CGPoint(x: 0, y: VOL.y1), [(0, 0xFF2A2B30), (1, 0xFF0E0F11)])
    let my = (VOL.y0 + VOL.y1) / 2
    c.move(to: CGPoint(x: VOL.x0 + 6, y: my)); c.addLine(to: CGPoint(x: VOL.x0 + 11, y: my))
    c.move(to: CGPoint(x: VOL.x1 - 11.5, y: my)); c.addLine(to: CGPoint(x: VOL.x1 - 5.5, y: my))
    c.move(to: CGPoint(x: VOL.x1 - 8.5, y: my - 3)); c.addLine(to: CGPoint(x: VOL.x1 - 8.5, y: my + 3))
    c.setStrokeColor(color(0xFFF2F2F5)); c.setLineWidth(W(1.3)); c.strokePath()

    // the round keys
    for name in ["POWER", "MIC", "BACK", "ROUND", "HOME", "INPUT", "MENU"] {
        let key = KEYS[name]!, x = key.x, y = key.y, kr = key.r
        let l = lit[name] ?? 0
        if l > 0 { glow(x, y, kr * 2.5, l) }
        c.addPath(circlePath(x, y, kr + 0.7)); c.setFillColor(l > 0 ? mix(0x26FFFFFF, 0xFF8FC0FF, l) : color(0x26FFFFFF)); c.fillPath()
        let face = circlePath(x, y, kr)
        fillLinear(c, face, CGPoint(x: x, y: y - kr), CGPoint(x: x, y: y + kr), [(0, 0xFF2B2C31), (1, 0xFF0D0E10)])
        fillLinear(c, face, CGPoint(x: x, y: y - kr), CGPoint(x: x, y: y + kr), [(0, 0xFF66A8FF), (1, 0xFF2C6FE0)], l)
        keySymbol(c, name, x, y, kr, mix(0xFFE4E4E8, 0xFFFFFFFF, l), W(kr < 9.5 ? 1.15 : 1.25))
        if let p = ring[name] { holdRing(x, y, kr, p) }
    }

    // fade the lower part out
    c.setBlendMode(.destinationIn)
    let fade = CGGradient(colorsSpace: srgb, colors: [color(0xFFFFFFFF), color(0x00FFFFFF)] as CFArray, locations: [0, 1])!
    c.drawLinearGradient(fade, start: CGPoint(x: 0, y: FADE_Y), end: CGPoint(x: 0, y: RB), options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
    c.endTransparencyLayer()
    c.restoreGState()
}

/// A round key's symbol (setup's icon()/icon_fill()), in remote units; s = the key's radius.
func keySymbol(_ c: CGContext, _ name: String, _ cx: Double, _ cy: Double, _ s: Double, _ ink: CGColor, _ lw: Double) {
    func P(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: cx + x * s, y: cy + y * s) }
    let deg = Double.pi / 180
    c.setStrokeColor(ink); c.setFillColor(ink); c.setLineWidth(lw)
    switch name {
    case "POWER":
        c.addArc(center: P(0, 0), radius: 0.42 * s, startAngle: -55 * deg, endAngle: 235 * deg, clockwise: false)
        c.move(to: P(0, -0.62)); c.addLine(to: P(0, -0.12))
        c.strokePath()
    case "MIC":
        c.move(to: P(-0.16, -0.18)); c.addLine(to: P(-0.16, -0.45))
        c.addArc(center: P(0, -0.45), radius: 0.16 * s, startAngle: .pi, endAngle: 2 * .pi, clockwise: false)
        c.addLine(to: P(0.16, -0.18))
        c.addArc(center: P(0, -0.18), radius: 0.16 * s, startAngle: 0, endAngle: .pi, clockwise: false)
        c.move(to: P(-0.36, -0.22))
        c.addArc(center: P(0, -0.22), radius: 0.36 * s, startAngle: .pi, endAngle: 0, clockwise: true)
        c.move(to: P(0, 0.14)); c.addLine(to: P(0, 0.5))
        c.move(to: P(-0.26, 0.5)); c.addLine(to: P(0.26, 0.5))
        c.strokePath()
    case "BACK":                                              // arrow pointing left on top, U-turn on the right
        c.move(to: P(-0.48, -0.2)); c.addLine(to: P(0.18, -0.2))
        c.addArc(center: P(0.18, 0.1), radius: 0.3 * s, startAngle: -.pi / 2, endAngle: .pi / 2, clockwise: false)
        c.addLine(to: P(-0.36, 0.4))
        c.move(to: P(-0.24, -0.44)); c.addLine(to: P(-0.48, -0.2)); c.addLine(to: P(-0.24, 0.04))
        c.strokePath()
    case "ROUND":
        c.addPath(circlePath(cx, cy, 0.4 * s)); c.strokePath()
        c.addPath(circlePath(cx, cy, 0.16 * s)); c.fillPath()
    case "HOME":
        c.move(to: P(-0.5, -0.02)); c.addLine(to: P(0, -0.48)); c.addLine(to: P(0.5, -0.02))
        c.move(to: P(-0.34, -0.14)); c.addLine(to: P(-0.34, 0.44)); c.addLine(to: P(0.34, 0.44)); c.addLine(to: P(0.34, -0.14))
        c.strokePath()
    case "INPUT":
        c.move(to: P(-0.04, -0.42)); c.addLine(to: P(0.42, -0.42)); c.addLine(to: P(0.42, 0.42)); c.addLine(to: P(-0.04, 0.42))
        c.move(to: P(-0.5, 0)); c.addLine(to: P(0.18, 0))
        c.move(to: P(-0.04, -0.2)); c.addLine(to: P(0.18, 0)); c.addLine(to: P(-0.04, 0.2))
        c.strokePath()
    case "MENU":
        for y in [-0.3, 0, 0.3] { c.move(to: P(-0.16, y)); c.addLine(to: P(0.5, y)) }
        c.strokePath()
        for y in [-0.3, 0, 0.3] { c.addPath(circlePath(cx - 0.42 * s, cy + y * s, 0.075 * s)) }
        c.fillPath()
    default: break
    }
}

/// The key's symbol (no letters: the clips hold no text).
func drawIcon(_ c: CGContext, _ name: String, _ r: CGRect, _ u: Double, _ ink: CGColor, _ lw: Double) {
    let cx = r.midX, cy = r.midY, s = r.height * 0.32
    c.setStrokeColor(ink)
    c.setFillColor(ink)
    c.setLineWidth(lw)
    switch name {
    case "POWER":
        c.addArc(center: CGPoint(x: cx, y: cy), radius: s, startAngle: -.pi / 2 + 0.7, endAngle: -.pi / 2 - 0.7 + 2 * .pi, clockwise: false)
        c.move(to: CGPoint(x: cx, y: cy - s * 1.2)); c.addLine(to: CGPoint(x: cx, y: cy - s * 0.1))
        c.strokePath()
    case "MIC":
        c.addPath(CGPath(roundedRect: CGRect(x: cx - s * 0.35, y: cy - s, width: s * 0.7, height: s * 1.3), cornerWidth: s * 0.35, cornerHeight: s * 0.35, transform: nil))
        c.move(to: CGPoint(x: cx, y: cy + s * 0.75)); c.addLine(to: CGPoint(x: cx, y: cy + s * 1.1))
        c.strokePath()
    case "OK":
        c.fillEllipse(in: CGRect(x: cx - u * 0.025, y: cy - u * 0.025, width: u * 0.05, height: u * 0.05))
    case "BACK":                                              // a U-turn arrow
        c.move(to: CGPoint(x: cx - s * 1.3, y: cy - s * 0.5))
        c.addLine(to: CGPoint(x: cx + s * 0.6, y: cy - s * 0.5))
        c.addArc(center: CGPoint(x: cx + s * 0.6, y: cy + s * 0.15), radius: s * 0.65, startAngle: -.pi / 2, endAngle: .pi / 2, clockwise: false)
        c.addLine(to: CGPoint(x: cx - s * 0.6, y: cy + s * 0.8))
        c.move(to: CGPoint(x: cx - s * 0.8, y: cy - s * 1.0)); c.addLine(to: CGPoint(x: cx - s * 1.3, y: cy - s * 0.5))
        c.addLine(to: CGPoint(x: cx - s * 0.8, y: cy))
        c.strokePath()
    case "HOME":
        c.move(to: CGPoint(x: cx - s, y: cy - s * 0.05)); c.addLine(to: CGPoint(x: cx, y: cy - s * 0.95))
        c.addLine(to: CGPoint(x: cx + s, y: cy - s * 0.05))
        c.move(to: CGPoint(x: cx - s * 0.7, y: cy - s * 0.3)); c.addLine(to: CGPoint(x: cx - s * 0.7, y: cy + s * 0.85))
        c.addLine(to: CGPoint(x: cx + s * 0.7, y: cy + s * 0.85)); c.addLine(to: CGPoint(x: cx + s * 0.7, y: cy - s * 0.3))
        c.strokePath()
    case "ROUND":
        c.strokeEllipse(in: CGRect(x: cx - s * 0.85, y: cy - s * 0.85, width: s * 1.7, height: s * 1.7))
        c.fillEllipse(in: CGRect(x: cx - s * 0.3, y: cy - s * 0.3, width: s * 0.6, height: s * 0.6))
    case "INPUT":                                             // an arrow into a box
        c.move(to: CGPoint(x: cx - s * 0.2, y: cy - s * 0.8)); c.addLine(to: CGPoint(x: cx + s * 1.0, y: cy - s * 0.8))
        c.addLine(to: CGPoint(x: cx + s * 1.0, y: cy + s * 0.8)); c.addLine(to: CGPoint(x: cx - s * 0.2, y: cy + s * 0.8))
        c.move(to: CGPoint(x: cx - s * 1.2, y: cy)); c.addLine(to: CGPoint(x: cx + s * 0.4, y: cy))
        c.move(to: CGPoint(x: cx, y: cy - s * 0.4)); c.addLine(to: CGPoint(x: cx + s * 0.4, y: cy)); c.addLine(to: CGPoint(x: cx, y: cy + s * 0.4))
        c.strokePath()
    case "MENU":                                              // dots and lines, as on the remote
        for i in -1...1 {                                     // dots first: a fill empties the current path
            let y = cy + Double(i) * s * 0.65
            c.fillEllipse(in: CGRect(x: cx - s * 1.25, y: y - lw * 0.6, width: lw * 1.2, height: lw * 1.2))
        }
        for i in -1...1 {
            let y = cy + Double(i) * s * 0.65
            c.move(to: CGPoint(x: cx - s * 0.6, y: y)); c.addLine(to: CGPoint(x: cx + s * 1.2, y: y))
        }
        c.strokePath()
    case "VOL":
        c.move(to: CGPoint(x: r.minX + r.width * 0.12, y: cy)); c.addLine(to: CGPoint(x: r.minX + r.width * 0.12 + s * 1.4, y: cy))
        let px = r.maxX - r.width * 0.12 - s * 0.7
        c.move(to: CGPoint(x: px - s * 0.7, y: cy)); c.addLine(to: CGPoint(x: px + s * 0.7, y: cy))
        c.move(to: CGPoint(x: px, y: cy - s * 0.7)); c.addLine(to: CGPoint(x: px, y: cy + s * 0.7))
        c.strokePath()
    default: break
    }
}

/// Signal arcs above the remote (it sends: pairing), p 0..1 through one wave train.
func drawPulse(_ c: CGContext, _ o: CGPoint, _ u: Double, _ p: Double) {
    let origin = CGPoint(x: o.x + u / 2, y: o.y - u * 0.05)
    for i in 0..<3 {
        let q = p * 1.6 - Double(i) * 0.3
        guard q > 0, q < 1 else { continue }
        let rr = u * (0.15 + 0.45 * q)
        c.addArc(center: origin, radius: rr, startAngle: -.pi / 2 - 0.6, endAngle: -.pi / 2 + 0.6, clockwise: false)
        c.setStrokeColor(color(BLUE, 1 - q))
        c.setLineWidth(max(1.5, u * 0.025))
        c.strokePath()
    }
}

/// The VAVA Chroma, drawn in the remote's dark-glass style after the user manual's drawings, seen from the rear and
/// above (3/4): the rear panel faces us, with its ports on the left half (HDMI 1, HDMI 2, HDMI 3 ARC, USB, audio out,
/// AV in, S/PDIF, Ethernet) and the power socket on the right; the top recedes, its recessed window at the back holds
/// the lens at the centre, and the power button sits just in front of the lens; the side shows its vent slats.
/// lit/ring: the power button's light and hold ring; usb 0 (out) ..1 (in the 4th port); beam 0..1: its picture.
func drawProjector(_ c: CGContext, _ W: Double, _ H: Double, lit: Double, ring: Double?, usb: Double, beam: Double) {
    let L = W * 0.60, D = L * 0.60, Hh = L * 0.17          // width, depth, height
    let kx = 0.36, ky = 0.30                                // oblique depth axis: +z (towards the front) goes up-right
    let ox = (W - (L + kx * D)) / 2, oy = H * 0.80          // rear face, bottom-left corner
    func P(_ x: Double, _ y: Double, _ z: Double) -> CGPoint { CGPoint(x: ox + x + z * kx, y: oy - y - z * ky) }
    func poly(_ pts: [CGPoint]) -> CGPath {
        let p = CGMutablePath(); p.addLines(between: pts); p.closeSubpath(); return p
    }
    func fill(_ p: CGPath, _ col: CGColor) { c.addPath(p); c.setFillColor(col); c.fillPath() }
    func edge(_ p: CGPath, _ a: UInt32 = 0x30FFFFFF) { c.addPath(p); c.setStrokeColor(color(a)); c.setLineWidth(1); c.strokePath() }
    /// A box from (x0,y0,z0) to (x1,y1,z1): its top, right side and near (z0) face.
    func box(_ x0: Double, _ y0: Double, _ z0: Double, _ x1: Double, _ y1: Double, _ z1: Double,
             near: CGColor, top: CGColor, side: CGColor) {
        let t = poly([P(x0, y1, z0), P(x1, y1, z0), P(x1, y1, z1), P(x0, y1, z1)])
        let s = poly([P(x1, y0, z0), P(x1, y0, z1), P(x1, y1, z1), P(x1, y1, z0)])
        let n = poly([P(x0, y0, z0), P(x1, y0, z0), P(x1, y1, z0), P(x0, y1, z0)])
        fill(t, top); fill(s, side); fill(n, near); edge(t, 0x26FFFFFF); edge(s, 0x1AFFFFFF); edge(n, 0x30FFFFFF)
    }
    let lw = max(1.2, L * 0.004)
    c.setLineCap(.round); c.setLineJoin(.round)

    // body: shadow, then side, top and rear faces
    let outline = poly([P(0, 0, 0), P(L, 0, 0), P(L, 0, D), P(L, Hh, D), P(0, Hh, D), P(0, Hh, 0)])
    c.saveGState()
    c.setShadow(offset: CGSize(width: 0, height: L * 0.02), blur: L * 0.06, color: color(0xCC000000))
    fill(outline, color(GLASS))
    c.restoreGState()
    let side = poly([P(L, 0, 0), P(L, 0, D), P(L, Hh, D), P(L, Hh, 0)])
    fill(side, color(0xFF101014)); edge(side, 0x1AFFFFFF)
    for i in 1...6 {                                        // heat vents: horizontal slats along the side
        let y = Hh * (0.18 + 0.12 * Double(i - 1))
        c.move(to: P(L, y, D * 0.12)); c.addLine(to: P(L, y, D * 0.88))
    }
    c.setStrokeColor(color(0x24FFFFFF)); c.setLineWidth(lw); c.strokePath()
    let top = poly([P(0, Hh, 0), P(L, Hh, 0), P(L, Hh, D), P(0, Hh, D)])
    fill(top, color(0xF0202026)); edge(top)
    let rear = CGPath(roundedRect: CGRect(x: ox, y: oy - Hh, width: L, height: Hh), cornerWidth: L * 0.015, cornerHeight: L * 0.015, transform: nil)
    fill(rear, color(0xF0141418)); edge(rear)

    // the recessed window across the top, at the back (the rear side), the lens at its centre
    let wz0 = D * 0.07, wz1 = D * 0.30
    let win = poly([P(L * 0.12, Hh, wz0), P(L * 0.88, Hh, wz0), P(L * 0.88, Hh, wz1), P(L * 0.12, Hh, wz1)])
    fill(win, mix(0xFF050507, 0xFF1A2740, beam)); edge(win, 0x1FFFFFFF)
    let lc = P(L / 2, Hh, (wz0 + wz1) / 2), lr = L * 0.045
    let lens = CGRect(x: lc.x - lr, y: lc.y - lr * 0.45, width: 2 * lr, height: lr * 0.9)
    c.saveGState()
    if beam > 0 { c.setShadow(offset: .zero, blur: L * 0.04 * beam, color: color(BLUE, beam)) }
    c.addEllipse(in: lens); c.setFillColor(mix(0xFF2A2A30, 0xFF9CC2FF, beam)); c.fillPath()
    c.restoreGState()
    c.addEllipse(in: lens); c.setStrokeColor(color(0x40FFFFFF)); c.setLineWidth(1); c.strokePath()

    // the power button: on the top, centred, just in front of the lens (the window's front edge)
    let bc = P(L / 2, Hh, wz1 + D * 0.05), br = L * 0.022
    let brect = CGRect(x: bc.x - br, y: bc.y - br, width: 2 * br, height: 2 * br)
    c.saveGState()
    if lit > 0 { c.setShadow(offset: .zero, blur: L * 0.03 * lit, color: color(BLUE, lit)) }
    c.addEllipse(in: brect)
    c.setFillColor(lit > 0 ? mix(0x24FFFFFF, BLUE, lit) : color(0x24FFFFFF)); c.fillPath()
    c.restoreGState()
    if let p = ring {                                       // hold progress around the button
        let cr = br + L * 0.012
        c.addArc(center: bc, radius: cr, startAngle: 0, endAngle: 2 * .pi, clockwise: false)
        c.setStrokeColor(color(0x26FFFFFF)); c.setLineWidth(lw * 1.4); c.strokePath()
        if p > 0 {
            c.saveGState()
            c.setShadow(offset: .zero, blur: L * 0.015, color: color(BLUE))
            c.addArc(center: bc, radius: cr, startAngle: -.pi / 2, endAngle: -.pi / 2 + 2 * .pi * min(1, p), clockwise: false)
            c.setStrokeColor(color(BLUE)); c.setLineWidth(lw * 1.8); c.strokePath()
            c.restoreGState()
        }
    }
    drawIcon(c, "POWER", brect.insetBy(dx: br * 0.25, dy: br * 0.25), L, mix(INK, INK_ON, lit), lw)

    // the rear panel: ports on the left half, the power socket on the right (as in the manual)
    let py = Hh * 0.5
    let panel = CGPath(roundedRect: CGRect(x: ox + L * 0.07, y: oy - py - Hh * 0.27, width: L * 0.40, height: Hh * 0.54),
                       cornerWidth: 4, cornerHeight: 4, transform: nil)
    fill(panel, color(0xFF0B0B0E)); edge(panel, 0x1FFFFFFF)
    func port(_ x: Double, _ w: Double, _ h: Double, _ round: Bool = false) {
        let r = CGRect(x: ox + x - w / 2, y: oy - py - h / 2, width: w, height: h)
        let p = round ? CGPath(ellipseIn: r, transform: nil) : CGPath(roundedRect: r, cornerWidth: min(w, h) * 0.25, cornerHeight: min(w, h) * 0.25, transform: nil)
        fill(p, color(0xFF000000)); c.addPath(p); c.setStrokeColor(color(INK, 0.55)); c.setLineWidth(lw * 0.8); c.strokePath()
    }
    let portX = [0.10, 0.14, 0.18, 0.225, 0.265, 0.30, 0.345, 0.405].map { $0 * L }
    for k in 0..<3 { port(portX[k], L * 0.016, Hh * 0.34) }                // HDMI 1, 2, 3 ARC
    port(portX[3], L * 0.011, Hh * 0.30)                                    // USB (4th)
    port(portX[4], L * 0.017, L * 0.017, true)                              // audio out
    port(portX[5], L * 0.017, L * 0.017, true)                              // AV in
    port(portX[6], L * 0.022, Hh * 0.24)                                    // S/PDIF
    port(portX[7], L * 0.036, Hh * 0.32)                                    // Ethernet
    let sock = CGPath(roundedRect: CGRect(x: ox + L * 0.76, y: oy - py - Hh * 0.22, width: L * 0.09, height: Hh * 0.44),
                      cornerWidth: 4, cornerHeight: 4, transform: nil)
    fill(sock, color(0xFF0B0B0E)); edge(sock, 0x33FFFFFF)
    port(L * 0.79, L * 0.008, Hh * 0.14); port(L * 0.82, L * 0.008, Hh * 0.14)

    // the picture: a soft fan of light rising from the lens onto the wall
    if beam > 0 {
        let a = P(L * 0.30, Hh, (wz0 + wz1) / 2), b = P(L * 0.70, Hh, (wz0 + wz1) / 2)
        let topY = H * 0.04, mid = (a.x + b.x) / 2, half = L * 0.62
        let fan = poly([a, b, CGPoint(x: mid + half, y: topY), CGPoint(x: mid - half, y: topY)])
        c.saveGState()
        c.addPath(fan); c.clip()
        let g = CGGradient(colorsSpace: srgb, colors: [color(BLUE, 0.45 * beam), color(BLUE, 0.06 * beam)] as CFArray, locations: [0, 1])!
        c.drawLinearGradient(g, start: CGPoint(x: 0, y: a.y), end: CGPoint(x: 0, y: topY), options: [])
        c.restoreGState()
        let wall = CGRect(x: mid - half, y: topY, width: 2 * half, height: H * 0.05)
        c.saveGState()
        c.setShadow(offset: .zero, blur: 18 * beam, color: color(BLUE, beam))
        c.addPath(CGPath(roundedRect: wall, cornerWidth: 6, cornerHeight: 6, transform: nil))
        c.setFillColor(color(0xFF9CC2FF, 0.55 * beam)); c.fillPath()
        c.restoreGState()
    }

    // the USB stick, nearest to us: it comes straight at the 4th port, its plug goes in
    let ux = portX[3], sw = L * 0.032, sh = Hh * 0.52, plug = L * 0.035, body = L * 0.13
    let tip = plug - (1 - ease(usb)) * (L * 0.30 + plug)   // z of the plug's end: +plug = all the way in
    if tip - plug < 0 {                                      // the part of the plug still outside the port
        box(ux - L * 0.006, py - Hh * 0.12, tip - plug, ux + L * 0.006, py + Hh * 0.12, min(0, tip),
            near: color(0xFFAEAEB2), top: color(0xFFD1D1D6), side: color(0xFF8E8E93))
    }
    let bz1 = tip - plug
    c.saveGState()
    c.setShadow(offset: .zero, blur: L * 0.02, color: color(0x99000000))
    box(ux - sw / 2, py - sh / 2, bz1 - body, ux + sw / 2, py + sh / 2, bz1,
        near: color(0xFF2A2A30), top: color(0xFF3A3A42), side: color(0xFF222228))
    c.restoreGState()
}

// ---- timeline -----------------------------------------------------------------------------------------------------
func ease(_ t: Double) -> Double { let x = max(0, min(1, t)); return x * x * (3 - 2 * x) }
func lerp(_ a: CGRect, _ b: CGRect, _ t: Double) -> CGRect {
    CGRect(x: a.minX + (b.minX - a.minX) * t, y: a.minY + (b.minY - a.minY) * t,
           width: a.width + (b.width - a.width) * t, height: a.height + (b.height - a.height) * t)
}

struct Frame { let img: CGImage?; let ring: CGRect?; let radius: Double; let step: Step }
/// One step on the timeline: shown for hold, its key pressed at the end of hold, still shown for tail (last step:
/// the end pause), then the transition (glide/fade/dip) to the next step. The loop restarts through black.
struct Segment { let start: Double; let hold: Double; let tail: Double; let trans: Double; let kind: String }

final class Clip {
    let a: Answer; let board: Board; let frames: [Frame]; var segs: [Segment] = []; var total = 0.0
    let W: Int, H: Int, scale: Double
    init(_ a: Answer, _ board: Board, _ frames: [Frame]) {
        self.a = a; self.board = board; self.frames = frames
        W = board.size[0]; H = board.size[1]; scale = Double(W) / CAP_W
        var t = 0.0
        for i in 0..<frames.count {
            let n = frames[(i + 1) % frames.count]
            let last = i == frames.count - 1
            let hold = frames[i].step.hold, tail = last ? board.end_hold : 0
            let kind = last || n.step.enter == "dip" ? "dip" : (n.step.shot == frames[i].step.shot ? "glide" : "fade")
            let trans = kind == "dip" ? board.dip : (kind == "glide" ? board.glide : board.fade)
            segs.append(Segment(start: t, hold: hold, tail: tail, trans: trans, kind: kind))
            t += hold + tail + trans
        }
        total = t
    }
    var frameCount: Int { Int((total * Double(board.fps)).rounded()) }

    /// Key brightness for the key pressed at the end of step i, at time t (wraps around the loop).
    func keyLight(_ i: Int, _ t: Double) -> Double {
        let s = segs[i], press = s.start + s.hold
        var d = t - press
        if d > total / 2 { d -= total }
        if d < -total / 2 { d += total }
        if d < -0.40 || d > 0.30 { return 0 }
        if d < -0.28 { return ease((d + 0.40) / 0.12) }
        if d > 0.12 { return 1 - ease((d - 0.12) / 0.18) }
        return 1
    }

    func render(_ t: Double, _ c: CGContext) {
        c.setFillColor(color(SCREEN))
        c.fill(CGRect(x: 0, y: 0, width: W, height: H))
        var i = segs.count - 1
        for k in 0..<segs.count where t >= segs[k].start { i = k }
        let s = segs[i], j = (i + 1) % frames.count
        let p = t < s.start + s.hold + s.tail ? 0 : (t - s.start - s.hold - s.tail) / s.trans
        let breathe = 0.85 + 0.15 * sin(t * 2 * .pi / 1.6)
        var black = 0.0
        switch s.kind {
        case "glide":
            base(frames[i], c, 1)
            let e = ease(p)
            if let r1 = frames[i].ring, let r2 = frames[j].ring { ringAt(lerp(r1, r2, e), frames[i].radius, c, breathe) }
            else if p > 0 {
                if let r1 = frames[i].ring { ringAt(r1, frames[i].radius, c, breathe * (1 - e)) }
                if let r2 = frames[j].ring { ringAt(r2, frames[j].radius, c, breathe * e) }
            } else if let r1 = frames[i].ring { ringAt(r1, frames[i].radius, c, breathe) }
        case "dip":
            if p < 0.5 {
                base(frames[i], c, 1)
                if let r = frames[i].ring { ringAt(r, frames[i].radius, c, breathe) }
                black = ease(p * 2)
                c.setFillColor(color(0xFF000000, black))
                c.fill(CGRect(x: 0, y: 0, width: W, height: H))
            } else {
                base(frames[j], c, 1)
                if let r = frames[j].ring { ringAt(r, frames[j].radius, c, breathe) }
                black = 1 - ease((p - 0.5) * 2)
                c.setFillColor(color(0xFF000000, black))
                c.fill(CGRect(x: 0, y: 0, width: W, height: H))
            }
        default:   // fade
            base(frames[i], c, 1)
            if p > 0 { base(frames[j], c, ease(p)) }
            if let r = frames[i].ring { ringAt(r, frames[i].radius, c, breathe * (1 - ease(p * 2))) }
            if let r = frames[j].ring, p > 0.5 { ringAt(r, frames[j].radius, c, breathe * ease(p * 2 - 1)) }
        }
        // remote
        var lit: [String: Double] = [:], ring: [String: Double] = [:]
        var pulse: Double? = nil
        for k in 0..<frames.count {
            if frames[k].step.pulse == true {                 // a pulse step needs no key
                let sk = segs[k]
                if t >= sk.start && t < sk.start + sk.hold { pulse = (t - sk.start) / sk.hold }
            }
            guard let keys = frames[k].step.key else { continue }
            if frames[k].step.key_hold == true {
                let sk = segs[k]
                if t >= sk.start && t < sk.start + sk.hold + 0.2 {
                    let pr = min(1, (t - sk.start) / sk.hold)
                    for key in keys { lit[key] = max(lit[key] ?? 0, min(1, (t - sk.start) / 0.15)); ring[key] = pr }
                }
            } else {
                let l = keyLight(k, t)
                if l > 0 { for key in keys { lit[key] = max(lit[key] ?? 0, l) } }
            }
        }
        if a.scene == "projector" {
            // the stick slides in during its step and stays plugged; the picture lights during the beam step,
            // with the button still lit and its ring full
            var usb = 0.0, beam = 0.0
            for k in 0..<frames.count {
                let sk = segs[k], into = t - sk.start
                if frames[k].step.usb == true, into >= 0 { usb = max(usb, min(1, into / 1.0)) }
                if frames[k].step.beam == true, into >= 0 {
                    beam = max(beam, ease(into / 0.8))
                    lit["POWER"] = max(lit["POWER"] ?? 0, 1 - ease((into - sk.hold * 0.5) / 0.6)); ring["POWER"] = ring["POWER"] ?? 1
                    if into > sk.hold * 0.5 + 0.6 { ring["POWER"] = nil }
                }
            }
            drawProjector(c, Double(W), Double(H), lit: lit["POWER"] ?? 0, ring: ring["POWER"], usb: usb, beam: beam)
            if black > 0 { c.setFillColor(color(0xFF000000, black)); c.fill(CGRect(x: 0, y: 0, width: W, height: H)) }
        }
        let place = a.remote ?? "left"
        if place == "none" { return }
        let u: Double, o: CGPoint
        if place == "center" {
            u = Double(H) * 0.70 / REMOTE_H
            o = CGPoint(x: (Double(W) - u) / 2, y: (Double(H) - u * REMOTE_H) / 2 + Double(H) * 0.06)
        } else {
            // the remote is tall and narrow (its faded lower end may reach the bottom edge)
            u = Double(W) * 0.085
            let m = Double(W) * 0.02
            // "left-mid": just under Home's Inputs row, over its Apps row, for clips whose screens end in a bottom bar
            let y = place == "left-mid" ? Double(H) * 0.38 : Double(H) - u * REMOTE_H
            o = CGPoint(x: place == "right" ? Double(W) - m - u : m, y: y)
        }
        drawRemote(c, o, u, lit: lit, ring: ring)
        if let pp = pulse { drawPulse(c, o, u, pp.truncatingRemainder(dividingBy: 1)) }
    }

    func base(_ f: Frame, _ c: CGContext, _ alpha: Double) {
        c.saveGState()
        c.setAlpha(alpha)
        if let img = f.img {
            // image drawn in the flipped (top-left) context: flip it back locally
            c.translateBy(x: 0, y: Double(H))
            c.scaleBy(x: 1, y: -1)
            c.interpolationQuality = .high
            c.draw(img, in: CGRect(x: 0, y: 0, width: W, height: H))
        } else {
            // no screen (answer 5): Prism's dark background with a soft blue glow
            let g = CGGradient(colorsSpace: srgb, colors: [color(0xFF16213A), color(SCREEN)] as CFArray, locations: [0, 1])!
            c.drawRadialGradient(g, startCenter: CGPoint(x: Double(W) / 2, y: Double(H) * 0.35), startRadius: 0,
                                 endCenter: CGPoint(x: Double(W) / 2, y: Double(H) * 0.35), endRadius: Double(W) * 0.6,
                                 options: [.drawsAfterEndLocation])
        }
        c.restoreGState()
    }

    /// The animated focus ring: Prism blue, a soft glow, breathing.
    func ringAt(_ r: CGRect, _ radius: Double, _ c: CGContext, _ alpha: Double) {
        guard alpha > 0.01 else { return }
        let rr = CGRect(x: r.minX * scale, y: r.minY * scale, width: r.width * scale, height: r.height * scale).insetBy(dx: -2, dy: -2)
        let rad = radius * scale + 2
        c.saveGState()
        c.setShadow(offset: .zero, blur: 10, color: color(BLUE, 0.9 * alpha))
        c.addPath(CGPath(roundedRect: rr, cornerWidth: rad, cornerHeight: rad, transform: nil))
        c.setStrokeColor(color(BLUE, alpha))
        c.setLineWidth(3)
        c.strokePath()
        c.restoreGState()
    }
}

// ---- encoding ----------------------------------------------------------------------------------------------------
func encode(_ clip: Clip, _ url: URL, quality: Double, progress: (Int) -> Void) -> Bool {
    try? FileManager.default.removeItem(at: url)
    guard let w = try? AVAssetWriter(outputURL: url, fileType: .mp4) else { return false }
    w.shouldOptimizeForNetworkUse = true                               // moov first
    let settings: [String: Any] = [
        AVVideoCodecKey: AVVideoCodecType.h264,
        AVVideoWidthKey: clip.W, AVVideoHeightKey: clip.H,
        AVVideoColorPropertiesKey: [AVVideoColorPrimariesKey: AVVideoColorPrimaries_ITU_R_709_2,
                                    AVVideoTransferFunctionKey: AVVideoTransferFunction_ITU_R_709_2,
                                    AVVideoYCbCrMatrixKey: AVVideoYCbCrMatrix_ITU_R_709_2],
        AVVideoCompressionPropertiesKey: [
            AVVideoQualityKey: quality,   // constant quality: an average bitrate smeared the text after each screen change
            AVVideoProfileLevelKey: AVVideoProfileLevelH264BaselineAutoLevel,   // the safe set for the TV SoC decoder
            AVVideoMaxKeyFrameIntervalKey: clip.board.fps * 4,
            AVVideoAllowFrameReorderingKey: false,
            AVVideoExpectedSourceFrameRateKey: clip.board.fps,
        ],
    ]
    let input = AVAssetWriterInput(mediaType: .video, outputSettings: settings)
    input.expectsMediaDataInRealTime = false
    let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
        kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
        kCVPixelBufferWidthKey as String: clip.W, kCVPixelBufferHeightKey as String: clip.H])
    w.add(input)                                                       // video only: no audio track at all
    guard w.startWriting() else { return false }
    w.startSession(atSourceTime: .zero)
    let n = clip.frameCount
    for f in 0..<n {
        while !input.isReadyForMoreMediaData { usleep(2000) }
        var pb: CVPixelBuffer?
        guard let pool = adaptor.pixelBufferPool, CVPixelBufferPoolCreatePixelBuffer(nil, pool, &pb) == kCVReturnSuccess, let buf = pb else { return false }
        CVPixelBufferLockBaseAddress(buf, [])
        let ctx = CGContext(data: CVPixelBufferGetBaseAddress(buf), width: clip.W, height: clip.H, bitsPerComponent: 8,
                            bytesPerRow: CVPixelBufferGetBytesPerRow(buf), space: srgb,
                            bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue)!
        ctx.translateBy(x: 0, y: Double(clip.H))                       // top-left based drawing
        ctx.scaleBy(x: 1, y: -1)
        clip.render(Double(f) / Double(clip.board.fps), ctx)
        CVPixelBufferUnlockBaseAddress(buf, [])
        if !adaptor.append(buf, withPresentationTime: CMTime(value: CMTimeValue(f), timescale: CMTimeScale(clip.board.fps))) { return false }
        progress(f + 1)
    }
    input.markAsFinished()
    let done = DispatchSemaphore(value: 0)
    w.finishWriting { done.signal() }
    done.wait()
    return w.status == .completed
}

// ---- render -------------------------------------------------------------------------------------------------------
func renderAll(_ board: Board, _ only: Set<String>) {
    try? FileManager.default.createDirectory(at: rawOut, withIntermediateDirectories: true)
    var clips: [Clip] = []
    var todo: [String] = [], made: [String] = []
    var shotCache: [String: CGImage] = [:]
    for a in board.answers {
        var frames: [Frame] = []
        var missing: [Step] = []
        if let why = a.todo {
            todo.append("- **\(a.id)**: " + (a.steps.isEmpty ? "no clip. " : "") + why)
        }
        for s in a.steps {
            if !missing.isEmpty { if let sh = s.shot, !FileManager.default.fileExists(atPath: shotsDir.appendingPathComponent(sh).path) { missing.append(s) }; continue }
            var img: CGImage? = nil
            if let sh = s.shot {
                if let c = shotCache[sh] { img = c }
                else if let c = readImage(shotsDir.appendingPathComponent(sh)) { shotCache[sh] = c; img = c }
                else { missing.append(s); continue }            // not captured yet: the clip ends before it
            }
            var ring: CGRect? = nil
            if let f = s.focus {
                var r = f.rect
                if let text = f.text, let sh = s.shot {
                    let rj = shotsDir.appendingPathComponent((sh as NSString).deletingPathExtension + ".rects.json")
                    if let d = try? Data(contentsOf: rj), let m = try? JSONSerialization.jsonObject(with: d) as? [String: [Double]], let v = m[text] { r = v }
                }
                if let v = r, v.count == 4 { ring = CGRect(x: v[0], y: v[1], width: v[2], height: v[3]) }
            }
            frames.append(Frame(img: img, ring: ring, radius: s.focus?.radius ?? 20, step: s))
        }
        if !missing.isEmpty {
            var seen = Set<String>()
            let names = missing.compactMap { $0.shot }.filter { seen.insert($0).inserted }
            let how = names.map { n -> String in
                let c = missing.first(where: { $0.shot == n })?.capture ?? ""
                return "`\(n)`" + (c.isEmpty ? "" : " (\(c))")
            }
            todo.append("- **\(a.id)**: " + (frames.isEmpty ? "no clip yet; " : "clip stops early; ") + "screens to capture: " + how.joined(separator: ", "))
        }
        let out = rawOut.appendingPathComponent("help_\(a.id).mp4")
        if frames.isEmpty {
            if only.isEmpty || only.contains(a.id) { try? FileManager.default.removeItem(at: out) }
            continue
        }
        made.append(a.id)
        if only.isEmpty || only.contains(a.id) { clips.append(Clip(a, board, frames)) }
    }
    let total = clips.reduce(0) { $0 + $1.frameCount }
    var done = 0
    var report: [String] = []
    for clip in clips {
        let out = rawOut.appendingPathComponent("help_\(clip.a.id).mp4")
        // the writer works in a temp folder (it leaves side files next to its output); only the finished clip moves
        // into res/raw, whose files must all be valid resource names
        let work = FileManager.default.temporaryDirectory.appendingPathComponent("help-anims-\(getpid())")
        try? FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
        let tmp = work.appendingPathComponent("help_\(clip.a.id).mp4")
        // constant quality, lowered until the file fits the size limit
        var q = 0.95
        var ok = false
        for attempt in 0..<6 {
            let before = done
            cols = columns()
            guard encode(clip, tmp, quality: q, progress: { f in if f % 6 == 0 { bar(before + f, total, "help_\(clip.a.id)" + (attempt > 0 ? " (smaller, try \(attempt + 1))" : "")) } }) else {
                fail("encoding help_\(clip.a.id).mp4 failed")
            }
            let size = (try? FileManager.default.attributesOfItem(atPath: tmp.path)[.size] as? Int) ?? Int.max
            if size <= clip.board.max_bytes {
                ok = true
                try? FileManager.default.removeItem(at: out)
                do { try FileManager.default.copyItem(at: tmp, to: out) } catch { fail("cannot write \(out.path): \(error)") }
                report.append(String(format: "help_%@.mp4  %5.1f s  %4d KB  quality %.2f", clip.a.id, clip.total, size / 1024, q))
                break
            }
            q -= 0.1
        }
        try? FileManager.default.removeItem(at: work)
        if !ok { fail("help_\(clip.a.id).mp4 stays over \(clip.board.max_bytes) bytes") }
        done += clip.frameCount
        bar(done, total, "help_\(clip.a.id) done")
    }
    print("")
    for r in report { print(r) }
    // TODO.md: what is still missing, for the next capture (capture.sh)
    var md = "# Help animations: screens still to capture\n\n"
    md += "Written by `swift tools/make-help-anims.swift render`; do not edit. Capture with `tools/help-anims/capture.sh`, "
    md += "review the masks (`masks.json`), then run `tools/help-anims/render.sh`.\n\n"
    md += "Clips made: " + (made.isEmpty ? "none" : made.joined(separator: ", ")) + "\n\n"
    md += todo.isEmpty ? "Nothing missing.\n" : todo.joined(separator: "\n") + "\n"
    try! md.write(to: dir.appendingPathComponent("TODO.md"), atomically: true, encoding: .utf8)
    print("TODO: \(todo.count) answer(s) need screens or a decision (tools/help-anims/TODO.md)")
}

// ---- main ---------------------------------------------------------------------------------------------------------
let args = CommandLine.arguments
let board = load(Board.self, "storyboards.json")
switch args.count > 1 ? args[1] : "" {
case "mask": maskAll(board)
case "render": renderAll(board, Set(args.dropFirst(2)))
default:
    print("usage: swift tools/make-help-anims.swift mask | render [a1 a2 ...]")
    exit(1)
}
