import SwiftUI
import CoreLocation
import UIKit
import UserNotifications

/// Own assignments and active shift controls for an approved rider device.
@MainActor
struct RiderWorkspaceView: View {
    @ObservedObject var push: RiderPush
    @State private var lastPushSync=Date.distantPast
    private struct Workspace: Decodable {
        let name: String
        let branchId: Int64
        let shift: String
        let locationStatus: String?
        let jobs: [Job]
    }

    private struct Job: Decodable, Identifiable {
        let orderNumber: String
        let state: String
        var id: String { orderNumber }
    }

    private struct TripList: Decodable {
        let trips: [Trip]
        let serverTimeMillis: Int64?
        let resolvedNotificationIds: [String]?
    }

    private struct TripClock {
        let serverTimeMillis: Int64
        let receivedAt = ContinuousClock().now

        func secondsRemaining(until deadline: Int64) -> Int64 {
            let elapsed = receivedAt.duration(to: ContinuousClock().now)
            let millis = elapsed.components.seconds * 1_000
                + elapsed.components.attoseconds / 1_000_000_000_000_000
            let remaining = max(0, deadline * 1_000 - serverTimeMillis - millis)
            return (remaining + 999) / 1_000
        }
    }
    private struct Trip: Decodable, Identifiable {
        let id: String
        let state: String
        let departure: Int64
        let expiresAt: Int64
        let revisionOf: String?
        let metres: Int64
        let returnAt: Int64
        let liveRoadForecast: Bool?
        let payout: Double?
        let stops: [Stop]
    }
    private struct Stop: Decodable, Identifiable {
        let orderId: Int64
        let orderNumber: String
        let state: String
        let sequence: Int
        let eta: Int64
        let address: String
        let preferredArrival: String?
        let customerPhone: String?
        let latitude: Double?
        let longitude: Double?
        var id: Int64 { orderId }
    }
    @StateObject private var position = RiderPosition()
    @State private var trips: [Trip] = []
    @State private var confirm: (trip: String, order: Int64)?
    @State private var deliveryCode = ""
    private struct BranchPickupCode: Decodable, Identifiable {
        let code: String?
        let expiresAt: String
        var id: String { expiresAt }
        var expiration: Date? {
            let formatter = ISO8601DateFormatter()
            formatter.formatOptions.insert(.withFractionalSeconds)
            return formatter.date(from: expiresAt) ?? ISO8601DateFormatter().date(from: expiresAt)
        }
    }
    @State private var branchPickupCode: BranchPickupCode?
    @State private var pickupTrip: String?
    @State private var staffCode = ""
    private let accent = Color(red: 0.08, green: 0.34, blue: 0.29)

    @Environment(\.scenePhase) private var phase
    @State private var token = DeviceAccess.read()
    @State private var username = ""
    @State private var phoneSignIn = false
    @State private var password = ""
    @State private var workspace: Workspace?
    @State private var busy = false
    @State private var revision = 0
    @State private var status = "Enter the username and device password from your branch supervisor."
    @State private var updateAvailable = false
    @State private var lastUpdateCheck=Date.distantPast
    @State private var activeShift = false
    @AppStorage("riderPendingShiftStop") private var pendingShiftStop = ""
    @AppStorage("riderTripUpdatePending") private var tripUpdatePending = false
    @State private var tripClock: TripClock?
    @State private var tripRecovery = ""
    @State private var tripSnapshotAvailable = false
    @State private var signOutConfirmation = false
    @State private var tab = "Today"
    @State private var earnings: RiderEarnings?
    @State private var lastEarningsLoad = Date.distantPast
    @State private var shiftKnown = false
    @State private var changingShift = false

    private var offersOnline: Bool {
        shiftKnown && workspace?.shift == "ACTIVE" && workspace?.locationStatus == "FRESH" && pendingShiftStop.isEmpty
    }

    private var availability: String {
        if !pendingShiftStop.isEmpty { return "Going offline…" }
        if changingShift { return "Going online…" }
        if !shiftKnown || workspace?.shift == "STALE" { return "Checking connection" }
        if offersOnline { return "Online" }
        return activeShift ? "Waiting for GPS" : "Offline"
    }

    var body: some View {
        NavigationStack {
            if phase == .active {
                List {
                    WorkspaceBanner(title: "Rider workspace", detail: "Start your shift, collect orders and confirm deliveries.",
                                    icon: "shippingbox.fill", accent: accent)
                    if DeviceAccess.read().isEmpty {
                        Section("Sign in to Gokul Rider") {
                            Button("Sign in with mobile number") { phoneSignIn = true }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.large)
                                .disabled(busy)
                                .sheet(isPresented: $phoneSignIn) {
                                    PhoneOtpSignIn(role: "rider") { session in
                                        guard phase == .active, !busy, DeviceAccess.read().isEmpty else { return }
                                DeviceAccess.save(session)
                                token = session
                                password = ""
                                Task { await refresh() }
                                    }
                                }
                            Text("Or use approved device credentials").font(.footnote).foregroundStyle(.secondary)
                            TextField("Username", text: $username)
                                .textContentType(.username)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                            SecureField("Device password", text: $password)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .onSubmit { Task { await signIn() } }
                            Button("Sign in") { Task { await signIn() } }
                                .buttonStyle(.borderedProminent)
                                .font(.subheadline.weight(.semibold))
                                .controlSize(.large)
                                .disabled(busy)
                            if !status.isEmpty { Text(status).foregroundStyle(.primary) }
                            Link("App installation & updates", destination: EnvironmentProbe.catalogue)
                        }
                    } else if tab == "Today" {
                        Button("Refresh trips") { Task { await refresh() } }.disabled(busy)
                    }
                    if !DeviceAccess.read().isEmpty { Text(status).foregroundStyle(.secondary) }
                    if tab == "Today" && !DeviceAccess.read().isEmpty && (tripUpdatePending || !tripRecovery.isEmpty) {
                        Section("Trip update") {
                            Text(tripUpdatePending ? "Trip update unconfirmed. Check the current trip before trying again." : tripRecovery)
                            Button("Check current trip") { Task { await refresh() } }.disabled(busy)
                            if tripSnapshotAvailable {
                                Button("Dismiss trip update") {
                                    tripUpdatePending = false
                                    tripRecovery = ""
                                }
                                .disabled(busy)
                            }
                        }
                    }
                    if tab == "Today", let workspace {
                        Section("\(workspace.name) · Branch \(workspace.branchId)") {
                            Toggle("Receive new offers", isOn: Binding(
                                get: { (activeShift || changingShift) && pendingShiftStop.isEmpty },
                                set: { goOnline in
                                    if goOnline {
                                        let state = CLLocationManager().authorizationStatus
                                        guard state == .authorizedAlways || state == .authorizedWhenInUse else {
                                            position.enable()
                                            status = "Allow precise location, then switch online."
                                            return
                                        }
                                    }
                                    Task { await refresh(goOnline ? "ACTIVE" : "PAUSED") }
                                }
                            )).disabled(busy || !pendingShiftStop.isEmpty)
                            Text(availability).font(.headline).foregroundStyle(accent)
                            Text(position.health(workspace.locationStatus, onDuty: activeShift)).foregroundStyle(.secondary)
                        }
                        Section("Available deliveries") {
                            Button("Find available deliveries") {
                                Task { await tripAction("rider/trips/find-available") }
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.large)
                            .disabled(busy || !offersOnline || !tripSnapshotAvailable || tripUpdatePending)
                            Text("Check for eligible work when there is no incoming offer.")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                        Section("Estimated today") {
                            Text(earnings.map { RiderEarnings.rupees($0.estimates.today) } ?? "Unavailable")
                                .font(.title.bold()).foregroundStyle(accent)
                            if let earnings { Text("\(earnings.estimates.today_deliveries) delivered") }
                        }
                        ForEach(trips) { trip in
                            Section {
                                VStack(alignment: .leading, spacing: 8) {
                                    Text("\(tripHeading(trip)) · \(trip.stops.count) stops")
                                        .font(.title2.bold()).foregroundStyle(accent)
                                    Text(String(format: "%.1f km · Pickup %@", Double(trip.metres)/1000, ist(trip.departure)))
                                        .foregroundStyle(.secondary)
                                    if trip.state == "IN_PROGRESS" {
                                        Text(trip.liveRoadForecast == true
                                             ? "Expected branch return \(ist(trip.returnAt))"
                                             : "Live road estimate unavailable. Confirm timing with dispatch.")
                                            .foregroundStyle(.secondary)
                                    }
                                    if let payout=trip.payout {Text(String(format:"Estimated payout ₹%.0f",payout)).font(.headline)}
                                }
                                if trip.state == "ACCEPTED" {
                                    Button("Enter branch pickup code") {
                                        staffCode = ""
                                        pickupTrip = trip.id
                                    }
                                    .buttonStyle(.borderedProminent).disabled(busy)
                                    Button("Staff using older app? Show your code") {
                                        Task { await showPickupCode(trip) }
                                    }.disabled(busy)
                                }
                                let nextOrder = trip.stops.first(where: { $0.state == "OUT_FOR_DELIVERY" })?.orderId
                                ForEach(trip.stops) { stop in
                                    HStack(alignment: .top, spacing: 12) {
                                        Text("\(stop.sequence)").font(.headline).foregroundStyle(.white)
                                            .padding(8).background(accent, in: Capsule()).accessibilityHidden(true)
                                        VStack(alignment: .leading,spacing: 5) {
                                            if trip.state == "IN_PROGRESS" && nextOrder == stop.orderId {
                                                Text("Next stop").font(.headline).foregroundStyle(accent)
                                            }
                                            Text(stop.orderNumber).font(.headline).accessibilityAddTraits(.isHeader)
                                            Text(stop.address).foregroundStyle(.secondary)
                                            if let preferred = stop.preferredArrival {
                                                Text("Preferred arrival: \(String(preferred.prefix(5))) IST (not guaranteed)").font(.footnote)
                                            }
                                            Text("\(stop.state.replacingOccurrences(of: "_", with:" ").capitalized)").font(.footnote)
                                            if (trip.state == "ACCEPTED" || trip.liveRoadForecast == true) && stop.state != "DELIVERED" {
                                                Text("Estimated arrival \(ist(stop.eta))").font(.footnote)
                                            }
                                            if trip.state == "ACCEPTED",
                                               let phone = stop.customerPhone?.filter({ $0 == "+" || $0.isASCII && $0.isNumber }),
                                               phone.range(of: #"^\+?[0-9]{8,15}$"#, options: .regularExpression) != nil,
                                               let call = URL(string: "tel:" + phone) {
                                                Link("Call customer", destination: call)
                                            }
                                            if trip.state == "IN_PROGRESS" && nextOrder == stop.orderId {
                                                if let url = directionsURL(stop) {
                                                    Link("Navigate to customer", destination: url)
                                                }
                                                if let phone = stop.customerPhone?.filter({ $0 == "+" || $0.isASCII && $0.isNumber }),
                                                   phone.range(of: #"^\+?[0-9]{8,15}$"#, options: .regularExpression) != nil,
                                                   let call = URL(string: "tel:" + phone) {
                                                    Link("Call customer", destination: call)
                                                }
                                                Button("Enter delivery code") { deliveryCode="";confirm = (trip.id, stop.orderId) }.disabled(busy)
                                            }
                                        }
                                    }
                                }
                                if trip.state == "OFFERED" {
                                    if trip.revisionOf != nil {Text("Revised offer — review stops and payout. Declining keeps your accepted trip.").font(.headline)}
                                    TimelineView(.periodic(from: .now, by: 1)) { _ in
                                        let remaining = tripClock?.secondsRemaining(until: trip.expiresAt)
                                        let deadline = remaining.map { $0 == 0 ? "Offer expired" : "Respond within \($0) seconds" }
                                        Text(deadline ?? "Respond before the offer closes")
                                            .font(.footnote).monospacedDigit()
                                        Button("Accept trip") { Task { await decide(trip, accept: true) } }
                                            .buttonStyle(.borderedProminent).disabled(busy || !offersOnline || !tripSnapshotAvailable || remaining == 0)
                                        Button("Decline trip", role: .destructive) { Task { await decide(trip, accept: false) } }
                                            .buttonStyle(.borderless).disabled(busy || !offersOnline || !tripSnapshotAvailable || remaining == 0)
                                    }
                                }
                            }
                        }
                        Section("My deliveries") {
                            if workspace.jobs.isEmpty { Text("No active assignments.") }
                            ForEach(workspace.jobs) { job in
                                Text("\(job.orderNumber) · \(job.state.capitalized)")
                            }
                        }
                    }
                    if !token.isEmpty && tab == "Earnings" {
                        RiderPayoutSection(earnings: earnings, profile: false, token: token, reload: loadEarnings)
                            .id("earnings-" + token)
                    }
                    if !token.isEmpty && tab == "Profile" {
                        RiderPayoutSection(earnings: earnings, profile: true, token: token, reload: loadEarnings)
                            .id("profile-" + token)
                        Section("Device settings") {
                            Button("Enable location for matching") { position.enable() }
                            Button("Enable delivery alerts") { Task { status = await push.enable() } }
                            Text(push.health).font(.footnote).foregroundStyle(.secondary)
                            Link("App installation & updates", destination: EnvironmentProbe.catalogue)
                            if updateAvailable { Text("A newer Gokul Rider build is available.") }
                            Button("Sign out", role: .destructive) { signOutConfirmation = true }
                        }
                    }
                }
                .safeAreaInset(edge: .bottom) {
                    if !token.isEmpty {
                        WorkspaceTabBar(titles: ["Today", "Earnings", "Profile"], icons: ["house", "wallet.bifold", "person.crop.circle"],
                                        selection: $tab, accent: accent)
                        .onChange(of: tab) { _ in Task { await loadEarnings() } }
                    }
                }
                .navigationTitle("Gokul Rider")
                .navigationBarTitleDisplayMode(.inline)
                .tint(accent)
            } else {
                Text("Gokul Rider").accessibilityAddTraits(.isHeader)
            }
        }
        .confirmationDialog("Sign out of this device?", isPresented: $signOutConfirmation, titleVisibility: .visible) {
            Button("Sign out", role: .destructive, action: signOut)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Location sharing stops on this phone. A supervisor must approve this device again.")
        }
        .sheet(item: $branchPickupCode) { proof in
            VStack(spacing: 22) {
                Text("Branch pickup code").font(.title.bold())
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    if let expiry = proof.expiration, expiry > context.date, let code = proof.code {
                        let remaining = max(0, Int(ceil(expiry.timeIntervalSince(context.date))))
                        Text(code).font(.system(size: 48, weight: .bold, design: .monospaced))
                            .privacySensitive()
                        Text("Show this code to branch staff at pickup. Expires in \(remaining / 60):" + String(format: "%02d", remaining % 60))
                            .multilineTextAlignment(.center)
                    } else {
                        Text("Pickup code unavailable").font(.headline)
                        if let expiry = proof.expiration, expiry > context.date {
                            Text("Ask staff to check the current code. Retry after \(ist(Int64(expiry.timeIntervalSince1970))).")
                        } else {
                            Text("Close this screen and request a new code.")
                        }
                    }
                }
                Button("Done") { branchPickupCode = nil }.buttonStyle(.borderedProminent)
            }
            .padding(26)
        }
        .alert("Confirm branch pickup", isPresented: Binding(get: { pickupTrip != nil }, set: {
            if !$0 { pickupTrip = nil; staffCode = "" }
        })) {
            SecureField("6-digit code from shop staff", text: $staffCode).keyboardType(.numberPad)
            Button("Confirm") {
                if let trip = pickupTrip, staffCode.range(of: "^[0-9]{6}$", options: .regularExpression) != nil {
                    let code = staffCode
                    Task { await tripAction("rider/trips/\(trip)/confirm-pickup", body: ["code": code]) }
                } else { status = "Enter the six-digit branch pickup code." }
                pickupTrip = nil; staffCode = ""
            }
            Button("Cancel", role: .cancel) { pickupTrip = nil; staffCode = "" }
        } message: { Text("Enter the staff code after checking the packages.") }
        .alert("Enter delivery code",isPresented:Binding(get:{confirm != nil},set:{if !$0 {confirm=nil;deliveryCode=""}})) {
            SecureField("4-digit delivery code",text:$deliveryCode).keyboardType(.numberPad)
            Button("Confirm") {
                if let stop=confirm, deliveryCode.range(of:"^[0-9]{4}$",options:.regularExpression) != nil {
                    let code=deliveryCode
                    Task {await tripAction("rider/trips/\(stop.trip)/stops/\(stop.order)/complete",body:["code":code])}
                } else {status="Enter the customer's four-digit delivery code."}
                confirm=nil;deliveryCode=""
            }
            Button("Cancel",role:.cancel){confirm=nil;deliveryCode=""}
        } message: {Text("Ask for the customer's private code only after all items have been handed over.")}
        .onChange(of: push.openedOffer) { _ in
            if phase == .active && !DeviceAccess.read().isEmpty { Task { await refresh() } }
        }
        .task(id: phase) {
            guard phase == .active else {
                revision += 1; workspace = nil; trips = []; tripSnapshotAvailable = false
                branchPickupCode = nil
        pickupTrip = nil; staffCode = ""
                return
            }
            while !Task.isCancelled {
                if !DeviceAccess.read().isEmpty { await refresh(activeShift ? "HEARTBEAT" : nil) }
                try? await Task.sleep(for: .seconds(8))
            }
        }
    }

    private func signIn() async {
        guard !busy else { return }
        guard !username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !password.isEmpty else {
            status = "Enter your username and device password."
            return
        }
        busy = true
        let currentRevision = revision
        status = "Signing in…"
        do {
            let session = try await DeviceAPI.signIn(role: "rider", username: username, password: password)
            busy = false
            guard !Task.isCancelled, phase == .active, revision == currentRevision else { return }
            token = session
            password = ""
            DeviceAccess.save(session)
            await refresh()
        } catch {
            busy = false
            guard !Task.isCancelled, phase == .active, revision == currentRevision else { return }
            if let failure = error as? DeviceAPI.Failure, [400, 401, 403].contains(failure.status) {
                status = "The username or device password is incorrect. Check the details from your supervisor."
            } else {
                status = "Could not sign in. Check your connection and try again."
            }
        }
    }

    private func refresh(_ command: String? = nil) async {
        let entered = token.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !busy else { return }
        guard entered.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil else {
            status = "Enter the rider credential issued by your branch supervisor."
            return
        }
        busy = true
        let requestRevision = revision
        changingShift = command == "ACTIVE"
        defer { busy = false; changingShift = false }
        do {
            if command == "PAUSED" || command == "OFF_DUTY" {
                guard let command, entered == DeviceAccess.read() else { return }
                pendingShiftStop = command
                position.stop()
            }
            let replayStop = !pendingShiftStop.isEmpty && entered == DeviceAccess.read()
                && (command == nil || command == "HEARTBEAT")
            if let shiftCommand = replayStop ? pendingShiftStop : command {
                _ = try await DeviceAPI.request("rider/shift", method: "POST", token: entered, body: ["state": shiftCommand])
                guard !Task.isCancelled, revision == requestRevision,
                      token.trimmingCharacters(in: .whitespacesAndNewlines) == entered else { return }
                if shiftCommand != "HEARTBEAT" { pendingShiftStop = "" }
            }
            let data = try await DeviceAPI.request("rider/workspace", token: entered)
            let result = try JSONDecoder().decode(Workspace.self, from: data)
            guard !Task.isCancelled, phase == .active, revision == requestRevision,
                  token.trimmingCharacters(in: .whitespacesAndNewlines) == entered else { return }
            if entered != DeviceAccess.read() { DeviceAccess.save(entered) }
            workspace = result
            shiftKnown = true
            if Date().timeIntervalSince(lastEarningsLoad) > 60 {
                lastEarningsLoad = .now
                Task { await loadEarnings() }
            }
            if Date().timeIntervalSince(lastPushSync)>60 {lastPushSync=Date();Task{await push.sync()}}
            activeShift = result.shift == "ACTIVE" || result.shift == "STALE"
            if activeShift && pendingShiftStop.isEmpty {
                position.start(token:entered)
            } else { position.stop() }
            if let tripData=try? await DeviceAPI.request("rider/trips",token:entered),
               let live=try? JSONDecoder().decode(TripList.self,from:tripData),
               !Task.isCancelled,phase == .active,revision == requestRevision,entered == DeviceAccess.read() {
                tripClock = live.serverTimeMillis.map { TripClock(serverTimeMillis: $0) }
                let resolved = Set((live.resolvedNotificationIds ?? []).map { $0.lowercased() })
                trips = live.trips.filter { $0.state != "OFFERED" || !resolved.contains($0.id.lowercased()) }
                tripSnapshotAvailable = true
                await push.clearResolved(live.resolvedNotificationIds ?? [])
                guard !Task.isCancelled, phase == .active, revision == requestRevision, entered == DeviceAccess.read() else { return }
            } else {
                guard !Task.isCancelled, phase == .active, revision == requestRevision,
                      entered == DeviceAccess.read() else { return }
                trips.removeAll { $0.state == "OFFERED" }
                tripSnapshotAvailable = false
                status = "Trip list unavailable. Refresh to check your assignments."
                return
            }
            status = "Device approved"
            if Date().timeIntervalSince(lastUpdateCheck)>300 {lastUpdateCheck=Date();updateAvailable = await DeviceAPI.updateAvailable() }
        } catch {
            guard !Task.isCancelled, phase == .active, revision == requestRevision,
                  token.trimmingCharacters(in: .whitespacesAndNewlines) == entered else { return }
            shiftKnown = false
            trips.removeAll { $0.state == "OFFERED" }
            tripSnapshotAvailable = false
            if let failure = error as? DeviceAPI.Failure, [401,403].contains(failure.status) {
                pendingShiftStop = ""
                tripUpdatePending = false
                tripRecovery = ""
                DeviceAccess.clear()
                token = ""
                workspace = nil
                trips = []
                earnings = nil
                tab = "Today"
                lastEarningsLoad = .distantPast
                activeShift = false
                position.stop()
                status = "Device access expired or was revoked. Ask your supervisor to reapprove it."
            } else {
                status = "Could not confirm your shift. Reconnect and refresh before taking a job."
            }
        }
    }

    private func loadEarnings() async {
        let active = token
        guard !active.isEmpty, active == DeviceAccess.read() else { return }
        guard let data = try? await DeviceAPI.request("rider/payouts", token: active),
              let response = try? JSONDecoder().decode(RiderEarnings.self, from: data),
              !Task.isCancelled, active == DeviceAccess.read() else { return }
        earnings = response
    }

    private func tripHeading(_ trip: Trip) -> String {
        switch trip.state {
        case "IN_PROGRESS": return "Current trip"
        case "ACCEPTED": return "Upcoming pickup"
        case "OFFERED": return trip.revisionOf == nil ? "New offer" : "Revised offer"
        default: return trip.state.replacingOccurrences(of: "_", with: " ").capitalized
        }
    }

    private func directionsURL(_ stop: Stop) -> URL? {
        let destination: String
        if let latitude = stop.latitude, let longitude = stop.longitude,
           latitude.isFinite, longitude.isFinite, abs(latitude) <= 90, abs(longitude) <= 180 {
            destination = "\(latitude),\(longitude)"
        } else {
            destination = stop.address
        }
        guard !destination.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        var url = URLComponents()
        url.scheme = "https"
        url.host = "maps.apple.com"
        url.queryItems = [URLQueryItem(name: "daddr", value: destination)]
        return url.url
    }

    private func decide(_ trip: Trip, accept: Bool) async {
        await tripAction("rider/trips/\(trip.id)/decision", body: ["accept": accept ? "true" : "false"])
    }

    private func ist(_ seconds:Int64)->String {
        let formatter=DateFormatter();formatter.timeZone=TimeZone(identifier:"Asia/Kolkata");formatter.dateFormat="h:mm a 'IST'"
        return formatter.string(from:Date(timeIntervalSince1970:Double(seconds)))
    }

    private func showPickupCode(_ trip: Trip) async {
        let credential = DeviceAccess.read()
        guard !busy, phase == .active, !credential.isEmpty else { return }
        busy = true
        defer { busy = false }
        do {
            let data = try await DeviceAPI.request("rider/trips/\(trip.id)/pickup-code",
                                                   method: "POST", token: credential)
            let proof = try JSONDecoder().decode(BranchPickupCode.self, from: data)
            guard phase == .active, credential == DeviceAccess.read() else { return }
            branchPickupCode = proof
        } catch {
            if phase == .active, credential == DeviceAccess.read() {
                status = "Could not get your pickup code. Check your shift and try again."
            }
        }
    }

    private func tripAction(_ path:String,body:[String:String]?=nil) async {
        let old=DeviceAccess.read()
        guard !busy,!old.isEmpty else{return}
        busy=true
        tripUpdatePending = true
        tripSnapshotAvailable = false
        let uncertain = "Trip update unconfirmed. Check the current trip before trying again."
        var feedback = ""
        do {
            _ = try await DeviceAPI.request(path, method: "POST", token: old, body: body)
        } catch let failure as DeviceAPI.Failure {
            if [408, 429].contains(failure.status) || failure.status >= 500 {
                feedback = uncertain
            } else if path.hasSuffix("/find-available") && failure.status == 409 {
                feedback = "No eligible delivery offer right now. Try again shortly."
            } else if path.hasSuffix("/confirm-pickup") && [400, 409].contains(failure.status) {
                feedback = "Pickup not confirmed. Check the code from shop staff."
            } else if path.hasSuffix("/complete") && [400, 409].contains(failure.status) {
                feedback = "Delivery rejected. Check the customer code and current stop."
            } else {
                feedback = "Decision rejected. Review the current trip before trying again."
            }
        } catch {
            feedback = uncertain
        }
        busy = false
        if old == DeviceAccess.read() {
            if feedback.isEmpty, path.hasSuffix("/decision") {
                let parts = path.split(separator: "/")
                if parts.count == 4 { await push.clearOffer(String(parts[2])) }
                guard old == DeviceAccess.read() else { return }
            }
            tripUpdatePending = feedback == uncertain
            tripRecovery = feedback
            await refresh()
        }
    }

    private func signOut() {
        let old = DeviceAccess.read()
        revision += 1
        pendingShiftStop = ""
        tripUpdatePending = false
        tripSnapshotAvailable = false
        tripRecovery = ""
        branchPickupCode = nil
        pickupTrip = nil; staffCode = ""
        DeviceAccess.clear()
        UNUserNotificationCenter.current().removeAllDeliveredNotifications()
        lastPushSync=Date.distantPast
        token = ""
        earnings = nil
        tab = "Today"
        shiftKnown = false
        lastEarningsLoad = .distantPast
        workspace = nil
        trips = []
        activeShift = false
        position.stop()
        status = "Signed out. If offline, ask your supervisor to revoke the device."
        if !old.isEmpty {
            Task { _ = try? await DeviceAPI.request("rider/session", method: "DELETE", token: old) }
        }
    }
}


/// Shares live samples only while the server-confirmed shift is active.
@MainActor
private final class RiderPosition:NSObject,ObservableObject,CLLocationManagerDelegate {
    private let manager=CLLocationManager()
    @Published private var authorization: CLAuthorizationStatus = .notDetermined
    private var token:String?
    private var lastSent=Date.distantPast
    private var sending=false
    override init(){
        super.init()
        manager.delegate=self
        authorization = manager.authorizationStatus
        manager.desiredAccuracy=kCLLocationAccuracyHundredMeters
        manager.distanceFilter=kCLDistanceFilterNone
        manager.pausesLocationUpdatesAutomatically=false
        manager.showsBackgroundLocationIndicator=true
    }
    func enable() {
        if authorization == .denied || authorization == .restricted {
            if let settings = URL(string: UIApplication.openSettingsURLString) {
                UIApplication.shared.open(settings)
            }
        } else {
            manager.requestWhenInUseAuthorization()
        }
    }

    func health(_ serverStatus: String?, onDuty: Bool) -> String {
        guard onDuty else {
            return serverStatus == "STALE" ? "Shift connection is stale. Refresh to confirm." : "Location sharing is paused while off shift."
        }
        guard authorization == .authorizedWhenInUse || authorization == .authorizedAlways else {
            return "Allow location in Settings to receive trips."
        }
        return serverStatus == "FRESH" ? "Location current" : "Waiting for a fresh GPS fix. Move outside if needed."
    }
    func start(token:String){
        guard manager.authorizationStatus == .authorizedWhenInUse || manager.authorizationStatus == .authorizedAlways else{return}
        guard self.token != token else{return}
        self.token=token
        lastSent=Date.distantPast
        manager.allowsBackgroundLocationUpdates=true
        manager.startUpdatingLocation()
    }
    func stop(){
        token=nil
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates=false
    }
    func locationManagerDidChangeAuthorization(_ manager:CLLocationManager){
        authorization = manager.authorizationStatus
        if manager.authorizationStatus != .authorizedWhenInUse && manager.authorizationStatus != .authorizedAlways {stop()}
    }
    func locationManager(_ manager:CLLocationManager,didUpdateLocations locations:[CLLocation]){
        guard let current=token, current==DeviceAccess.read(), let fix=locations.last,
              !sending, Date().timeIntervalSince(lastSent)>=10,
              Date().timeIntervalSince(fix.timestamp)<90,fix.horizontalAccuracy>=0,fix.horizontalAccuracy<=100 else{return}
        lastSent=Date();sending=true
        Task{
            defer{sending=false}
            guard token==current,current==DeviceAccess.read() else{return}
            do {
                _ = try await DeviceAPI.request("rider/location",method:"POST",token:current,
                   body:["latitude":String(fix.coordinate.latitude),"longitude":String(fix.coordinate.longitude),"sampledAtMillis":String(Int64(fix.timestamp.timeIntervalSince1970*1000)),"accuracy":String(fix.horizontalAccuracy)])
            } catch let failure as DeviceAPI.Failure {
                if [401,403,409].contains(failure.status),token==current {stop()}
            } catch {/* Server expires stale presence; retry on next fresh location. */}
        }
    }
    func locationManager(_ manager:CLLocationManager,didFailWithError error:Error){}
}
