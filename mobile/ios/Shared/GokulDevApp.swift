import SwiftUI
import UIKit

@main
struct GokulDevApp: App {
#if GOKUL_STAFF
    @UIApplicationDelegateAdaptor(StaffPush.self) private var push
#else
    @UIApplicationDelegateAdaptor(RiderPush.self) private var push
#endif
    var body: some Scene {
        WindowGroup {
#if GOKUL_STAFF
            StaffQueueView(push: push)
#else
            RiderWorkspaceView(push: push)
#endif
        }
    }
}

/// The Android and iOS DEV apps check the same public, read-only endpoint.
struct EnvironmentView: View {
    let appName: String

    private enum Connection: String {
        case idle = "Check whether the DEV backend is reachable."
        case checking = "Checking connection…"
        case available = "Connected to the DEV backend."
        case unavailable = "Could not reach the DEV backend. Check your connection and retry."
    }

    @State private var connection = Connection.idle

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text("Development environment")
                        .font(.title2.bold())
                        .accessibilityAddTraits(.isHeader)
                    Text("https://api-dev.gokulsweets.in")
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                    Text(connection.rawValue)
                        .accessibilityIdentifier("dev.connection.status")
                    Button("Check connection") {
                        connection = .checking
                        Task {
                            connection = await EnvironmentProbe.isAvailable() ? .available : .unavailable
                            UIAccessibility.post(notification: .announcement, argument: connection.rawValue)
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .disabled(connection == .checking)
                }
                .frame(maxWidth: 480, alignment: .leading)
                .padding()
                .frame(maxWidth: .infinity)
            }
            .navigationTitle(appName)
        }
    }
}
