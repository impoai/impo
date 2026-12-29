import UIKit
import AGenUI
import InstantClient

/// Runs after bindings resolve, including edits and list-template values.
final class GeneratedRichTextFunction: NSObject, AGenUI.Function {
    let functionConfig = FunctionConfig(name: "impoRichText")
    func execute(context: FunctionCallContext, params: String) -> FunctionResult {
        let args = (try? JSONSerialization.jsonObject(with: Data(params.utf8))) as? [String: Any]
        let text = GeneratedUIAppearance.richText(args?["text"] as? String ?? "")
        let encoded = (try? JSONEncoder().encode(text)) ?? Data("\"\"".utf8)
        return .success(value: String(decoding: encoded, as: UTF8.self))
    }
}

/// AGenUI 1.7's calendar-only parser assumes UTC while its picker uses the local
/// calendar. Keep the SDK component contract and use UIKit's native picker.
final class GeneratedDateTimeComponent: Component {
    private let label = UILabel()
    private let picker = UIDatePicker()
    private let button = UIButton(type: .system)
    private var enableDate = true
    private var enableTime = false
    init(componentId: String, properties: [String: Any]) {
        super.init(componentId: componentId, componentType: "DateTimeInput", properties: properties)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
    override func createView() {
        super.createView()
        label.font = .preferredFont(forTextStyle: .body)
        label.adjustsFontForContentSizeCategory = true
        label.textColor = .label
        picker.preferredDatePickerStyle = .wheels
        picker.locale = Locale(identifier: "en_US")
        button.contentHorizontalAlignment = .leading
        button.titleLabel?.font = .preferredFont(forTextStyle: .body)
        button.addTarget(self, action: #selector(openPicker), for: .touchUpInside)
        addSubview(label); addSubview(button)
        configure()
    }
    override func updateProperties(_ diff: [String: DiffValue]) {
        super.updateProperties(diff)
        configure()
    }
    private func configure() {
        enableTime = properties["enableTime"] as? Bool ?? false
        enableDate = properties["enableDate"] as? Bool ?? !enableTime
        if !enableDate && !enableTime { enableDate = true }
        label.text = properties["label"] as? String ?? (enableDate ? String(localized: "Date") : String(localized: "Time"))
        picker.accessibilityLabel = label.text
        button.accessibilityLabel = label.text
        picker.datePickerMode = enableDate && enableTime ? .dateAndTime : enableTime ? .time : .date
        picker.timeZone = .current
        picker.minimumDate = (properties["min"] as? String).flatMap { GeneratedUIDate.parse($0, date: enableDate, time: enableTime) }
        picker.maximumDate = (properties["max"] as? String).flatMap { GeneratedUIDate.parse($0, date: enableDate, time: enableTime) }
        if let value = properties["value"] as? String, let date = GeneratedUIDate.parse(value, date: enableDate, time: enableTime) {
            picker.setDate(date, animated: false)
            button.setTitle(GeneratedUIDate.format(date, date: enableDate, time: enableTime), for: .normal)
        } else {
            button.setTitle(enableDate ? String(localized: "Choose date") : String(localized: "Choose time"), for: .normal)
        }
        setNeedsLayout()
    }
    override func layoutSubviews() {
        super.layoutSubviews()
        let labelHeight = min(28, max(0, bounds.height - 44))
        label.frame = CGRect(x: 0, y: 0, width: bounds.width, height: labelHeight)
        let top = labelHeight > 0 ? labelHeight + 4 : 0
        button.frame = CGRect(x: 0, y: top, width: bounds.width, height: max(0, bounds.height - top))
    }
    @objc private func openPicker() {
        var responder: UIResponder? = self
        while responder != nil && !(responder is UIViewController) { responder = responder?.next }
        guard let presenter = responder as? UIViewController else { return }
        let controller = UIViewController()
        controller.title = label.text
        controller.view.backgroundColor = .systemBackground
        picker.translatesAutoresizingMaskIntoConstraints = false
        controller.view.addSubview(picker)
        NSLayoutConstraint.activate([
            picker.leadingAnchor.constraint(equalTo: controller.view.safeAreaLayoutGuide.leadingAnchor),
            picker.trailingAnchor.constraint(equalTo: controller.view.safeAreaLayoutGuide.trailingAnchor),
            picker.topAnchor.constraint(equalTo: controller.view.safeAreaLayoutGuide.topAnchor),
            picker.bottomAnchor.constraint(equalTo: controller.view.safeAreaLayoutGuide.bottomAnchor)
        ])
        controller.navigationItem.leftBarButtonItem = UIBarButtonItem(systemItem: .cancel, primaryAction: UIAction { [weak controller] _ in controller?.dismiss(animated: true) })
        controller.navigationItem.rightBarButtonItems = [
            UIBarButtonItem(systemItem: .done, primaryAction: UIAction { [weak self, weak controller] _ in
                guard let self else { return }
                commit(GeneratedUIDate.format(picker.date, date: enableDate, time: enableTime))
                controller?.dismiss(animated: true)
            }),
            UIBarButtonItem(title: String(localized: "Clear"), primaryAction: UIAction { [weak self, weak controller] _ in self?.commit(""); controller?.dismiss(animated: true) })
        ]
        let navigation = UINavigationController(rootViewController: controller)
        navigation.modalPresentationStyle = .pageSheet
        navigation.sheetPresentationController?.detents = [.medium(), .large()]
        presenter.present(navigation, animated: true)
    }
    private func commit(_ value: String) {
        properties["value"] = value
        syncState(["value": value])
        configure()
    }
}

/// The released SDK's icon map omits its catalog's media names. Reuse Impo's
/// shared Lucide assets so every advertised preset has the same native glyph.
final class GeneratedIconComponent: Component {
    private let image = UIImageView()
    private static let names = [
        "accountCircle": "circle-user-round", "add": "plus", "arrowBack": "arrow-left", "arrowForward": "arrow-right",
        "attachFile": "paperclip", "calendarToday": "calendar-days", "call": "phone", "camera": "camera",
        "check": "check", "close": "x", "delete": "trash-2", "download": "download", "edit": "pencil", "event": "calendar",
        "error": "circle-alert", "fastForward": "fast-forward", "favorite": "heart", "favoriteOff": "heart-off", "folder": "folder",
        "help": "circle-help", "home": "house", "info": "info", "locationOn": "map-pin", "lock": "lock", "lockOpen": "lock-open",
        "mail": "mail", "menu": "menu", "moreVert": "ellipsis-vertical", "moreHoriz": "ellipsis", "notificationsOff": "bell-off",
        "notifications": "bell", "pause": "pause", "payment": "credit-card", "person": "user", "phone": "phone", "photo": "image",
        "play": "play", "print": "printer", "refresh": "refresh-cw", "rewind": "rewind", "search": "search", "send": "send",
        "settings": "settings", "share": "share-2", "shoppingCart": "shopping-cart", "skipNext": "skip-forward", "skipPrevious": "skip-back",
        "star": "star", "starHalf": "star-half", "starOff": "star-off", "stop": "square", "upload": "upload", "visibility": "eye",
        "visibilityOff": "eye-off", "volumeDown": "volume-1", "volumeMute": "volume-x", "volumeOff": "volume-x", "volumeUp": "volume-2", "warning": "triangle-alert"
    ]
    init(componentId: String, properties: [String: Any]) {
        super.init(componentId: componentId, componentType: "Icon", properties: properties)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
    override func createView() {
        super.createView()
        image.contentMode = .scaleAspectFit
        image.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addSubview(image)
        configure()
    }
    override func updateProperties(_ diff: [String: DiffValue]) { super.updateProperties(diff); configure() }
    private func configure() {
        if let name = properties["name"] as? String, let asset = Self.names[name] {
            image.image = UIImage(named: "ImpoIcon-\(asset)")?.withRenderingMode(.alwaysTemplate)
        }
        image.tintColor = .label
        if let styles = properties["styles"] as? [String: Any],
           let color = styles["color"] as? String,
           case let .color(value) = CSSPropertyParser.parseColor(color) {
            image.tintColor = value
        }
        image.accessibilityLabel = (properties["accessibility"] as? [String: Any])?["label"] as? String
    }
    override func layoutSubviews() { super.layoutSubviews(); image.frame = bounds }
}
