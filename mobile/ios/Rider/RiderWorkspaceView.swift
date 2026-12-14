import SwiftUI

/// Own assignments and active shift controls for an approved rider device.
@MainActor
struct RiderWorkspaceView: View {
    private struct Workspace: Decodable {
        let name: String
        let branchId: Int64
        let shift: String
        let jobs: [Job]
    }

    private struct Job: Decodable, Identifiable {
        let orderNumber: String
        let state: String
        var id: String { orderNumber }
    }

    @Environment(\.scenePhase) private var phase
    @State private var token = DeviceAccess.read()
    @State private var workspace: Workspace?
    @State private var busy = false
    @State private var revision = 0
    @State private var status = "Enter the credential approved by your branch supervisor."
    @State private var updateAvailable = false
    @State private var activeShift = false

    var body: some View {
        NavigationStack {
            if phase == .active {
                List {
                    Section("Device access") {
                        SecureField("Approved rider credential", text: $token)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .onChange(of: token) { value in
                                if value != DeviceAccess.read() { DeviceAccess.clear(); workspace = nil; activeShift = false }
                            }
                        Button("Sign in / Refresh") { Task { await refresh() } }.disabled(busy)
                        if workspace != nil || !DeviceAccess.read().isEmpty {
                            Button("Sign out", role: .destructive, action: signOut)
                        }
                        Text(status).foregroundStyle(.secondary)
                        if updateAvailable { Text("A newer Gokul Rider build is available.") }
                    }
                    if let workspace {
                        Section("\(workspace.name) · Branch \(workspace.branchId)") {
                            Text(workspace.shift.replacingOccurrences(of: "_", with: " ").capitalized)
                            Button("Start shift") { Task { await refresh("ACTIVE") } }.disabled(busy)
                            Button("Pause shift") { Task { await refresh("PAUSED") } }.disabled(busy)
                            Button("End shift") { Task { await refresh("OFF_DUTY") } }.disabled(busy)
                        }
                        Section("My deliveries") {
                            if workspace.jobs.isEmpty { Text("No active assignments.") }
                            ForEach(workspace.jobs) { job in
                                Text("\(job.orderNumber) · \(job.state.capitalized)")
                            }
                        }
                    }
                }
                .navigationTitle("Rider workspace")
            } else {
                Text("Gokul Rider").accessibilityAddTraits(.isHeader)
            }
        }
        .task(id: phase) {
            guard phase == .active else { revision += 1; workspace = nil; return }
            while !Task.isCancelled {
                if !DeviceAccess.read().isEmpty { await refresh(activeShift ? "HEARTBEAT" : nil) }
                try? await Task.sleep(for: .seconds(25))
            }
        }
    }

    private func refresh(_ command: String? = nil) async {
        let entered = token.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !busy, entered.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil else { return }
        busy = true
        let requestRevision = revision
        defer { busy = false }
        do {
            if let command {
                _ = try await DeviceAPI.request("rider/shift", method: "POST", token: entered, body: ["state": command])
            }
            let data = try await DeviceAPI.request("rider/workspace", token: entered)
            let result = try JSONDecoder().decode(Workspace.self, from: data)
            guard !Task.isCancelled, phase == .active, revision == requestRevision,
                  token.trimmingCharacters(in: .whitespacesAndNewlines) == entered else { return }
            if entered != DeviceAccess.read() { DeviceAccess.save(entered) }
            workspace = result
            activeShift = result.shift == "ACTIVE"
            status = "Device approved"
            if command == nil { updateAvailable = await DeviceAPI.updateAvailable() }
        } catch {
            guard !Task.isCancelled, phase == .active, revision == requestRevision,
                  token.trimmingCharacters(in: .whitespacesAndNewlines) == entered else { return }
            workspace = nil
            if let failure = error as? DeviceAPI.Failure, [401,403].contains(failure.status) {
                DeviceAccess.clear()
                token = ""
                activeShift = false
                status = "Device access expired or was revoked. Ask your supervisor to reapprove it."
            } else {
                status = "Could not confirm your shift. Reconnect and refresh before taking a job."
            }
        }
    }

    private func signOut() {
        let old = DeviceAccess.read()
        revision += 1
        DeviceAccess.clear()
        token = ""
        workspace = nil
        activeShift = false
        status = "Signed out. If you were offline, dispatch presence expires automatically."
        if !old.isEmpty {
            Task { _ = try? await DeviceAPI.request("rider/shift", method: "POST", token: old, body: ["state": "OFF_DUTY"]) }
        }
    }
}
