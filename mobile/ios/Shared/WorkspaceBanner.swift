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

/// The two workspaces share one bottom bar with role-specific destinations.
struct WorkspaceTabBar: View {
    let titles: [String]
    let icons: [String]
    @Binding var selection: String
    let accent: Color

    var body: some View {
        HStack(spacing: 4) {
            ForEach(titles.indices, id: \.self) { index in
                let title = titles[index]
                let selected = title == selection
                Button { selection = title } label: {
                    VStack(spacing: 3) {
                        Image(systemName: icons[index]).font(.body.weight(.medium))
                            .frame(minWidth: 48, minHeight: 27)
                            .background(selected ? accent.opacity(0.12) : Color.clear, in: Capsule())
                        Text(title).font(.caption.weight(selected ? .semibold : .regular))
                    }
                    .frame(maxWidth: .infinity, minHeight: 52)
                    .foregroundStyle(selected ? accent : Color.secondary)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 4)
        .background(.regularMaterial)
        .overlay(alignment: .top) { Divider() }
    }
}
