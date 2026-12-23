import Foundation

public enum AppIdentifier {
    /// Removes the developer's team from an identifier as the filter reports it, for example
    /// `ABCDE12345.com.example.app`. Apple's own apps have none, or start with a dot.
    public static func bundleIdentifier(from source: String) -> String? {
        var parts = source.split(separator: ".", omittingEmptySubsequences: true)
        if let first = parts.first, first.count == 10, first.allSatisfy({ $0.isASCII && ($0.isUppercase || $0.isNumber) }), parts.count > 1 {
            parts.removeFirst()
        }
        return parts.isEmpty ? nil : parts.joined(separator: ".")
    }

    /// The app's own identifier, also when called from one of its extensions.
    public static let ownApp: String = {
        let identifier = Bundle.main.bundleIdentifier ?? "com.mazmk.speedbreaker"
        guard Bundle.main.bundleURL.pathExtension == "appex", let dot = identifier.lastIndex(of: ".") else { return identifier }
        return String(identifier[..<dot])
    }()

    /// iOS doesn't tell apps each other's names, so the common ones are built in.
    public static func displayName(for identifier: String) -> String? { names[identifier] }

    private static let names = [
        "com.apple.mobilesafari": "Safari", "com.apple.AppStore": "App Store", "com.apple.mobilemail": "Mail",
        "com.apple.MobileSMS": "Messages", "com.apple.facetime": "FaceTime", "com.apple.Maps": "Maps",
        "com.apple.Music": "Music", "com.apple.podcasts": "Podcasts", "com.apple.tv": "Apple TV", "com.apple.news": "News",
        "com.google.ios.youtube": "YouTube", "com.google.chrome.ios": "Chrome", "com.google.Gmail": "Gmail",
        "com.google.Maps": "Google Maps", "com.burbn.instagram": "Instagram", "com.facebook.Facebook": "Facebook",
        "com.facebook.Messenger": "Messenger", "net.whatsapp.WhatsApp": "WhatsApp", "com.atebits.Tweetie2": "X",
        "com.zhiliaoapp.musically": "TikTok", "com.toyopagroup.picaboo": "Snapchat", "com.netflix.Netflix": "Netflix",
        "com.spotify.client": "Spotify", "com.reddit.Reddit": "Reddit", "ph.telegra.Telegraph": "Telegram",
        "com.hammerandchisel.discord": "Discord", "com.tinyspeck.chatlyio": "Slack", "com.linkedin.LinkedIn": "LinkedIn",
        "org.mozilla.ios.Firefox": "Firefox", "com.amazon.Amazon": "Amazon",
    ]
}
