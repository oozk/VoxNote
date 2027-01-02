import AppKit
// how the system draws each app's icon, as Finder does
let apps = CommandLine.arguments.dropFirst(2)
let sizes = [128, 64, 32, 16]
let w = 300, h = 150 * apps.count
let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: w, pixelsHigh: h, bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
NSColor(white: 0.95, alpha: 1).setFill(); NSRect(x: 0, y: 0, width: w, height: h).fill()
for (i, a) in apps.enumerated() {
  let icon = NSWorkspace.shared.icon(forFile: a); var x = 8
  for s in sizes { icon.draw(in: NSRect(x: x, y: h - 150 * (i + 1) + 11, width: s, height: s)); x += s + 12 }
}
try! rep.representation(using: .jpeg, properties: [.compressionFactor: 0.85])!.write(to: URL(fileURLWithPath: CommandLine.arguments[1]))
