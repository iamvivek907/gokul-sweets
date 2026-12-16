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
        case idle = "Check whether the backend is reachable."
        case checking = "Checking connection…"
        case available = "Connected to the backend."
        case unavailable = "Could not reach the backend. Check your connection and retry."
    }

    @State private var connection = Connection.idle

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text("App connection")
                        .font(.title2.bold())
                        .accessibilityAddTraits(.isHeader)
                    Text(EnvironmentProbe.origin.absoluteString)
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
