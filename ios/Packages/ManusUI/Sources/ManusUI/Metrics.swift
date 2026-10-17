import CoreGraphics

public enum ManusSpace {
    public static let s1: CGFloat = 4
    public static let s2: CGFloat = 8
    public static let s3: CGFloat = 12
    public static let s4: CGFloat = 16
    public static let s5: CGFloat = 20
    public static let s6: CGFloat = 24
    public static let s8: CGFloat = 32
    public static let s10: CGFloat = 40
}

public enum ManusRadii {
    public static let sm: CGFloat = 8
    /// Elements: fields, rows, small tiles.
    public static let md: CGFloat = 12
    public static let lg: CGFloat = 16
    /// Containers: cards and grouped surfaces.
    public static let xl: CGFloat = 22
    /// Confirmations and large floating panels.
    public static let xxl: CGFloat = 28
}

public enum ManusLayout {
    public static let pageInset: CGFloat = 22
    public static let headerHeight: CGFloat = 60
    public static let touchTarget: CGFloat = 44
    public static let hairline: CGFloat = 0.33
    public static let replyGap: CGFloat = ManusSpace.s4
    public static let turnGap: CGFloat = 22
}
