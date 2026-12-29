#if os(iOS)
import AVFoundation
import UIKit

@MainActor final class FacePreview: UIControl {
    private let glass = UIView()
    private let indicator = UIView()
    private let wait = UIActivityIndicatorView(style: .medium)
    private let guide = UIImageView(image: UIImage(systemName: "face.dashed"))
    private var camera: AVCaptureVideoPreviewLayer?
    private var right = true
    private var hasFace: Bool?
    private var insets = GameWebEngine.Insets()
    private let mint = UIColor(red: 0.38, green: 1, blue: 0.78, alpha: 1)
    private let gold = UIColor(red: 1, green: 0.78, blue: 0.36, alpha: 1)

    override init(frame: CGRect) {
        super.init(frame: frame)
        isAccessibilityElement = true
        accessibilityTraits = .button
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.32
        layer.shadowRadius = 6
        layer.shadowOffset = CGSize(width: 0, height: 3)
        glass.clipsToBounds = true
        glass.backgroundColor = UIColor(white: 0.08, alpha: 0.94)
        glass.layer.cornerCurve = .continuous
        glass.layer.borderWidth = 2
        glass.layer.borderColor = UIColor.white.withAlphaComponent(0.8).cgColor
        glass.isUserInteractionEnabled = false
        addSubview(glass)
        wait.color = .white
        glass.addSubview(wait)
        wait.startAnimating()
        guide.tintColor = gold
        guide.contentMode = .scaleAspectFit
        guide.isHidden = true
        guide.layer.shadowColor = UIColor.black.cgColor
        guide.layer.shadowOpacity = 0.8
        guide.layer.shadowRadius = 2
        guide.layer.shadowOffset = .zero
        glass.addSubview(guide)
        indicator.layer.borderWidth = 1
        indicator.layer.borderColor = UIColor.black.withAlphaComponent(0.55).cgColor
        indicator.isHidden = true
        glass.addSubview(indicator)
        addTarget(self, action: #selector(swap), for: .touchUpInside)
    }

    required init?(coder: NSCoder) { nil }

    @objc private func swap() {
        right.toggle()
        place(insets)
    }

    func place(_ area: GameWebEngine.Insets) {
        guard let host = superview else { return }
        insets = area
        let box = host.bounds.inset(by: UIEdgeInsets(top: area.top, left: area.left, bottom: area.bottom, right: area.right))
        let side = floor(max(0, min(88, box.width * 0.22, box.height * 0.18)))
        let x = right ? box.maxX - side - 8 : box.minX + 8
        let next = CGRect(x: x, y: box.minY + min(56, box.height * 0.16), width: side, height: side)
        if frame != next { frame = next }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        glass.frame = bounds
        glass.layer.cornerRadius = bounds.width * 0.24
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        camera?.frame = glass.bounds
        CATransaction.commit()
        wait.center = CGPoint(x: bounds.midX, y: bounds.midY)
        guide.frame = bounds.insetBy(dx: bounds.width * 0.23, dy: bounds.height * 0.23)
        indicator.frame = CGRect(x: bounds.maxX - 17, y: bounds.maxY - 17, width: 9, height: 9)
        indicator.layer.cornerRadius = 4.5
    }

    func attach(_ session: AVCaptureSession) {
        let camera = AVCaptureVideoPreviewLayer(session: session)
        camera.videoGravity = .resizeAspectFill
        glass.layer.insertSublayer(camera, at: 0)
        self.camera = camera
        setNeedsLayout()
    }

    func orient(_ orientation: Int) {
        guard let connection = camera?.connection else { return }
        if connection.isVideoOrientationSupported, let direction = AVCaptureVideoOrientation(rawValue: orientation) {
            connection.videoOrientation = direction
        }
        if connection.isVideoMirroringSupported {
            connection.automaticallyAdjustsVideoMirroring = false
            connection.isVideoMirrored = true
        }
    }

    func track(_ found: Bool) {
        guard hasFace != found else { return }
        hasFace = found
        wait.stopAnimating()
        guide.isHidden = found
        indicator.isHidden = false
        indicator.backgroundColor = found ? mint : gold
        glass.layer.borderColor = (found ? mint : gold).cgColor
        if !found { glass.layer.removeAllAnimations() }
    }

    func hit() {
        guard hasFace == true else { return }
        let color = CABasicAnimation(keyPath: "borderColor")
        color.fromValue = UIColor.white.cgColor
        color.toValue = mint.cgColor
        color.duration = 0.22
        glass.layer.add(color, forKey: "match")
        let width = CABasicAnimation(keyPath: "borderWidth")
        width.fromValue = UIAccessibility.isReduceMotionEnabled ? 4 : 6
        width.toValue = 2
        width.duration = 0.22
        glass.layer.add(width, forKey: "rim")
    }
}
#endif
