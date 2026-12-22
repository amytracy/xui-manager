import SwiftUI
import AVFoundation
import Vision
import CoreImage

func qrImage(_ code: String) -> CGImage? {
    guard let generator = CIFilter(name:"CIQRCodeGenerator") else { return nil }
    generator.setValue(Data(code.utf8), forKey:"inputMessage")
    guard let output = generator.outputImage else { return nil }
    let padded = output.composited(over:CIImage(color:.white).cropped(to:output.extent.insetBy(dx:-4,dy:-4)))
    let image = padded.transformed(by:CGAffineTransform(scaleX:8,y:8))
    return CIContext().createCGImage(image, from:image.extent)
}

func codes(_ handler: VNImageRequestHandler) -> [String] {
    let request = VNDetectBarcodesRequest()
    request.symbologies = [.qr]
    try? handler.perform([request])
    return request.results?.compactMap(\.payloadStringValue) ?? []
}

struct Camera: NSViewRepresentable {
    let result: (String?) -> Void

    func makeCoordinator() -> Reader { Reader(result) }

    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        let reader = context.coordinator
        let preview = AVCaptureVideoPreviewLayer(session:reader.session)
        preview.videoGravity = .resizeAspectFill
        view.layer = preview
        view.wantsLayer = true
        AVCaptureDevice.requestAccess(for:.video) { [weak reader] granted in
            reader?.queue.async { [weak reader] in
                guard let reader else { return }
                if granted { reader.start() } else { reader.emit(nil) }
            }
        }
        return view
    }

    func updateNSView(_ view: NSView, context: Context) {}

    static func dismantleNSView(_ view: NSView, coordinator: Reader) {
        coordinator.callback = nil
        coordinator.queue.async {
            coordinator.closed = true
            coordinator.session.stopRunning()
        }
    }

    final class Reader: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
        let session = AVCaptureSession()
        let queue = DispatchQueue(label:"mac.camera")
        var closed = false
        var callback: ((String?) -> Void)?
        private var previous = 0.0

        init(_ callback: @escaping (String?) -> Void) { self.callback = callback }

        func emit(_ value: String?) {
            DispatchQueue.main.async { self.callback?(value) }
        }

        func start() {
            guard !closed else { return }
            let output = AVCaptureVideoDataOutput()
            guard let device = AVCaptureDevice.default(for:.video),
                  let input = try? AVCaptureDeviceInput(device:device),
                  session.canAddInput(input) else { return emit(nil) }
            session.addInput(input)
            guard session.canAddOutput(output) else { return emit(nil) }
            if session.canSetSessionPreset(.high) { session.sessionPreset = .high }
            output.alwaysDiscardsLateVideoFrames = true
            output.setSampleBufferDelegate(self, queue:queue)
            session.addOutput(output)
            session.startRunning()
        }

        func captureOutput(_ output: AVCaptureOutput, didOutput sample: CMSampleBuffer,
                           from connection: AVCaptureConnection) {
            let time = ProcessInfo.processInfo.systemUptime
            guard time - previous > 0.14, let buffer = CMSampleBufferGetImageBuffer(sample) else { return }
            previous = time
            for code in codes(VNImageRequestHandler(cvPixelBuffer:buffer)) { emit(code) }
        }
    }
}
