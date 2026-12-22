import AppKit

// Reuse the rack and check mark from the Android launcher.
for size in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let pixels = size * scale
        let image = NSBitmapImageRep(bitmapDataPlanes:nil, pixelsWide:pixels, pixelsHigh:pixels,
            bitsPerSample:8, samplesPerPixel:4, hasAlpha:true, isPlanar:false,
            colorSpaceName:.deviceRGB, bytesPerRow:0, bitsPerPixel:0)!
        NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep:image)
        let context = NSGraphicsContext.current!.cgContext
        context.scaleBy(x:CGFloat(pixels)/100, y:CGFloat(pixels)/100)
        let navy = NSColor(srgbRed:0.12,green:0.23,blue:0.37,alpha:1)
        func box(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ r: CGFloat, _ color: NSColor) {
            color.setFill()
            NSBezierPath(roundedRect:NSRect(x:x,y:y,width:w,height:h), xRadius:r,yRadius:r).fill()
        }
        box(6,6,88,88,20,navy)
        box(22,54,56,20,5,.white)
        box(22,26,30,20,5,.white)
        box(30,61,6,6,1,navy)
        box(40,61,6,6,1,navy)
        box(30,33,6,6,1,navy)
        let tick = NSBezierPath()
        tick.move(to:NSPoint(x:59,y:36))
        tick.line(to:NSPoint(x:65,y:30))
        tick.line(to:NSPoint(x:78,y:45))
        tick.lineWidth = 6
        tick.lineCapStyle = .round
        tick.lineJoinStyle = .round
        NSColor(srgbRed:0.5,green:0.82,blue:0.68,alpha:1).setStroke()
        tick.stroke()
        NSGraphicsContext.current = nil
        let name = "icon_\(size)x\(size)" + (scale == 2 ? "@2x" : "")
        try image.representation(using:.png,properties:[:])!.write(to:URL(fileURLWithPath:"build/App.iconset/\(name).png"))
    }
}
