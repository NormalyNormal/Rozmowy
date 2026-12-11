import SwiftUI

/// Kolory takie jak w Rozmowach na Androidzie i na stronie.
enum Theme {
    static let ink = Color(red: 0x10 / 255, green: 0x13 / 255, blue: 0x0F / 255)
    static let panel = Color(red: 0x19 / 255, green: 0x1D / 255, blue: 0x18 / 255)
    static let panel2 = Color(red: 0x24 / 255, green: 0x2A / 255, blue: 0x22 / 255)
    static let lime = Color(red: 0xB7 / 255, green: 0xEE / 255, blue: 0x9D / 255)
    static let blue = Color(red: 0x8F / 255, green: 0xC8 / 255, blue: 0xFF / 255)
    static let soft = Color(red: 0xE7 / 255, green: 0xEA / 255, blue: 0xE3 / 255)
    static let muted = Color(red: 0x92 / 255, green: 0x99 / 255, blue: 0x8D / 255)
    static let error = Color(red: 0xFF / 255, green: 0x9E / 255, blue: 0x91 / 255)
}

/// Logo „r.” w zaokrąglonym kwadracie.
struct BrandMark: View {
    var size: CGFloat = 54
    var body: some View {
        Text("r.")
            .font(.system(size: size * 0.55, weight: .black))
            .foregroundStyle(Theme.ink)
            .frame(width: size, height: size)
            .background(Theme.lime, in: RoundedRectangle(cornerRadius: size * 0.3, style: .continuous))
    }
}

/// Pole tekstowe w stylu Rozmów.
struct RField: View {
    let title: String
    @Binding var text: String
    var secure = false
    var keyboard: UIKeyboardType = .default

    var body: some View {
        Group {
            if secure { SecureField(title, text: $text).keyboardType(keyboard) } else { TextField(title, text: $text).keyboardType(keyboard) }
        }
        .textInputAutocapitalization(keyboard == .default ? .sentences : .never)
        .autocorrectionDisabled(keyboard != .default)
        .padding(14)
        .background(Theme.ink, in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(Theme.panel2))
        .foregroundStyle(Theme.soft)
    }
}

struct PrimaryButton: View {
    let title: String
    var busy = false
    var color: Color = Theme.lime
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Text(busy ? "Chwila…" : title).font(.headline).frame(maxWidth: .infinity).padding(.vertical, 15)
                .foregroundStyle(color == Theme.panel2 ? Theme.lime : Theme.ink).background(color, in: RoundedRectangle(cornerRadius: 12))
        }
        .disabled(busy)
    }
}

func initials(_ name: String) -> String {
    let parts = name.split(separator: " ").prefix(2).compactMap { $0.first }
    return parts.isEmpty ? "?" : String(parts).uppercased()
}

struct Avatar: View {
    let label: String
    var color: Color = Theme.lime
    var size: CGFloat = 44
    var body: some View {
        Text(label).font(.system(size: size * 0.38, weight: .bold))
            .foregroundStyle(color == Theme.panel2 ? Theme.lime : Theme.ink)
            .frame(width: size, height: size)
            .background(color, in: RoundedRectangle(cornerRadius: size * 0.3, style: .continuous))
    }
}
