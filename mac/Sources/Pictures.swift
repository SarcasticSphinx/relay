import AppKit
import ImageIO

/// Makes pictures small enough for Bluetooth, and turns the phone's back into formats every Mac app can paste.
enum Pictures {
    /// Enough for a whole Mac or phone screen at full sharpness.
    private static let maxPixels = 5_500_000.0

    static func shrink(_ data: Data) -> Data? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let full = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        var options: [CFString: Any] = [kCGImageDestinationLossyCompressionQuality: 0.6]
        let scale = (maxPixels / Double(full.width) / Double(full.height)).squareRoot()
        if scale < 1 { options[kCGImageDestinationImageMaxPixelSize] = Int(Double(max(full.width, full.height)) * scale) }
        let out = NSMutableData()
        guard let to = CGImageDestinationCreateWithData(out, "public.heic" as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(to, full, options as CFDictionary)
        return CGImageDestinationFinalize(to) ? out as Data : nil
    }

    static func expand(_ data: Data) -> (png: Data, tiff: Data)? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        let rep = NSBitmapImageRep(cgImage: image)
        guard let png = rep.representation(using: .png, properties: [:]), let tiff = rep.tiffRepresentation else { return nil }
        return (png, tiff)
    }
}
