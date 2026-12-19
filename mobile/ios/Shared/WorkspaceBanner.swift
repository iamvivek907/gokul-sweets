import SwiftUI

/// A role-specific heading that scales with system text size and remains readable in dark mode.
struct WorkspaceBanner: View {
    let title: LocalizedStringKey
    let detail: LocalizedStringKey
    let icon: String
    let accent: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label("Gokul Sweets", systemImage: icon)
                .font(.subheadline.weight(.semibold))
            Text(title).font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
            Text(detail).font(.body)
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(20)
        .background(accent, in: RoundedRectangle(cornerRadius: 22))
        .listRowInsets(EdgeInsets(top: 8, leading: 0, bottom: 8, trailing: 0))
        .listRowBackground(Color.clear)
    }
}
