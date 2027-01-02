import SwiftUI
import UserNotifications

/// Operates the acceptance queue for the branch assigned to an approved staff device.
@MainActor
struct StaffQueueView: View {
    @Environment(\.scenePhase) private var scenePhase
    let push: StaffPush
    @State private var credential = DeviceAccess.read()
    @State private var username = ""
    @State private var phoneSignIn = false
    @State private var password = ""
    @State private var attempts: [String: Attempt] = [:]
    @State private var declineOrder: String?
    @State private var declineReason = ""
    @State private var alertStatus = ""
    @State private var updateAvailable = false
    @State private var orderSearch = ""
    @State private var activeSearch = ""
    @State private var queueScope = "pending"
    @State private var tab = "Orders"
    @State private var handover: PickupTrip?
    @State private var labels: Set<Int64> = []
    @State private var pickupCode = ""
    @State private var pickupExpiry: Date?
    @State private var olderRiderCode = ""
    @State private var proofGeneration = UUID()
    @State private var handingOver = false
    @State private var orderDetail: OrderDetail?
    private struct OrderDetail: Decodable, Identifiable {
        struct Item: Decodable { let name: String; let quantity: Int }
        let number: String; let status: String; let fulfillment: String; let total: Decimal; let paid: Bool
        let prepareBy: String?; let window: String?; let items: [Item]
        var id: String { number }
    }
    @State private var queuePage = 0
    @State private var queueCursors: [Int: String] = [:]

    private struct Attempt {
        let id = UUID()
        let action: String
        let reason: String
    }
    private struct PickupList:Decodable {let trips:[PickupTrip]}
    private struct PickupTrip:Decodable,Identifiable {
        let id:String;let rider:String;let state:String;let stops:[PickupStop]
    }
    private struct PickupStop:Decodable,Identifiable {
        let orderId:Int64;let orderNumber:String;let state:String
        var id:Int64 {orderId}
    }
    @State private var pickupTrips:[PickupTrip]=[]
    @State private var queue: StaffQueue?
    private static let credentialPrompt = "Enter the username and device password shown when this phone was approved."
    @State private var status = StaffQueueView.credentialPrompt
    @State private var request: Task<Void, Never>?
    @State private var signOutConfirmation = false
    private let accent = Color(red: 0.47, green: 0.12, blue: 0.22)

    var body: some View {
        NavigationStack {
            if scenePhase == .active {
                List {
                    WorkspaceBanner(title: "Staff order desk", detail: "Review paid orders and verify rider pickups.",
                                    icon: "takeoutbag.and.cup.and.straw.fill", accent: accent)
                    if DeviceAccess.read().isEmpty {
                        Section("Sign in to Gokul Staff") {
                            Button("Sign in with mobile number") { phoneSignIn = true }
                                .buttonStyle(.borderedProminent)
                                .controlSize(.large)
                                .disabled(request != nil)
                                .sheet(isPresented: $phoneSignIn) {
                                    PhoneOtpSignIn(role: "staff") { session in
                                        guard scenePhase == .active, request == nil, DeviceAccess.read().isEmpty else { return }
                                DeviceAccess.save(session)
                                credential = session
                                password = ""
                                Task { await push.sync() }
                                loadQueue()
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
                                .onSubmit(signIn)
                            Button("Sign in", action: signIn)
                                .buttonStyle(.borderedProminent)
                                .font(.subheadline.weight(.semibold))
                                .controlSize(.large)
                                .disabled(request != nil)
                            if !status.isEmpty { Text(status).foregroundStyle(.primary) }
                            Link("App installation & updates", destination: EnvironmentProbe.catalogue)
                        }
                    } else if tab == "Orders" {
                        Section("Find an order") {
                            TextField("Order number", text: $orderSearch)
                                .textInputAutocapitalization(.characters)
                                .autocorrectionDisabled()
                                .submitLabel(.search)
                                .onSubmit { openQueuePage(0, search: orderSearch) }
                            Button("Search orders") { openQueuePage(0, search: orderSearch) }
                                .buttonStyle(.borderedProminent).disabled(request != nil)
                            if !activeSearch.isEmpty {
                                Button("Clear search") {
                                    orderSearch = ""
                                    openQueuePage(0, search: "")
                                }.disabled(request != nil)
                            }
                        }
                        if activeSearch.isEmpty {
                            Picker("Order status", selection: $queueScope) {
                                Text("Needs reply").tag("pending")
                                Text("Preparing").tag("preparing")
                                Text("Ready").tag("ready")
                                Text("Handled").tag("handled")
                            }
                            .disabled(request != nil)
                            .onChange(of: queueScope) { _ in
                                if !DeviceAccess.read().isEmpty { openQueuePage(0, search: "") }
                            }
                        }
                        Button("Refresh queue") { openQueuePage(0, search: activeSearch) }.disabled(request != nil)
                    }
                    if !DeviceAccess.read().isEmpty {
                        Text(status).foregroundStyle(.secondary).accessibilityIdentifier("staff.queue.status")
                    }
                    if tab == "Orders", let queue, !queue.orders.isEmpty {
                        Section("Branch \(queue.branchId)") {
                            ForEach(queue.orders) { order in
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(order.orderNumber).font(.title3.bold()).accessibilityAddTraits(.isHeader)
                                    Text(order.state == "PENDING" ? "Needs a reply" : order.state.capitalized)
                                        .font(.subheadline.weight(.semibold))
                                    if let details = queue.summaries?[order.id] {
                                        Text("\(details.fulfillment == "DELIVERY" ? "Delivery" : "Store pickup") · \(details.items) items · \(details.total.formatted(.currency(code: "INR")))")
                                            .font(.footnote).foregroundStyle(.secondary)
                                    }
                                    if order.state == "PENDING", let deadline = order.responseDeadline {
                                        Text("Reply by \(deadline)").foregroundStyle(.secondary)
                                    }
                                    if let handler = order.handler {
                                        Text("Handled by \(handler)")
                                    }
                                    Button("View order details") { Task { await loadDetail(order.id) } }
                                        .buttonStyle(.borderless)
                                    if order.state == "PENDING" {
                                        VStack(alignment: .leading, spacing: 8) {
                                            if let attempt = attempts[order.id] {
                                                Button("Check or retry") { submit(order.id, attempt.action, attempt.reason) }
                                                    .buttonStyle(.bordered)
                                            } else {
                                                Button("Accept order") { submit(order.id, "ACCEPT", "") }
                                                    .buttonStyle(.borderedProminent)
                                                Button("Decline order", role: .destructive) {
                                                    declineReason = ""
                                                    declineOrder = order.id
                                                }.buttonStyle(.borderless)
                                            }
                                        }
                                        .controlSize(.large)
                                        .disabled(request != nil)
                                    }
                                }
                                .padding(.vertical, 4)
                            }
                        }
                    }
                    if tab == "Orders", let queue, let total = queue.total, (queue.page ?? 0) > 0 || queue.revision != nil {
                        let page = queue.page ?? 0
                        HStack {
                            Button("Previous") { openQueuePage(page - 1, search: activeSearch) }
                                .buttonStyle(.bordered).disabled(request != nil || page == 0)
                            Spacer()
                            Text("Page \(page + 1) · \(total) orders")
                                .font(.footnote.monospacedDigit())
                            Spacer()
                            Button("Next") { openQueuePage(page + 1, search: activeSearch) }
                                .buttonStyle(.bordered).disabled(request != nil || queue.revision == nil)
                        }
                    }
                    if tab == "Pickups" && !credential.isEmpty {
                        Section("Pickups") {
                            if pickupTrips.isEmpty { Text("No scheduled pickups.") }
                            ForEach(pickupTrips) { trip in
                                VStack(alignment:.leading,spacing:6) {
                                    Text("\(trip.rider) · \(trip.stops.count) stops").font(.headline)
                                    Text(trip.state.replacingOccurrences(of:"_",with:" ").capitalized).foregroundStyle(.secondary)
                                    ForEach(trip.stops) {stop in Text("\(stop.orderNumber) · \(stop.state.capitalized)").font(.subheadline)}
                                    if trip.state == "ACCEPTED" && !trip.stops.isEmpty &&
                                        trip.stops.allSatisfy({ $0.state == "READY_FOR_DELIVERY" }) {
                                        Button("Verify handover") { labels = []; pickupCode = ""; pickupExpiry = nil; olderRiderCode = ""; proofGeneration = UUID(); handover = trip }
                                            .buttonStyle(.borderedProminent)
                                    }
                                }
                            }
                        }
                    }
                    if tab == "Profile" && !credential.isEmpty {
                        Section("Device settings") {
                            Button("Enable staff alerts") { Task { alertStatus = await push.enable() } }
                            Button("Send test alert") { Task { await pushAction(test: true) } }
                            Button("Check alert health") { Task { await pushAction(test: false) } }
                            if !alertStatus.isEmpty { Text(alertStatus).foregroundStyle(.secondary) }
                            Link("App installation & updates", destination: EnvironmentProbe.catalogue)
                            if updateAvailable { Text("A newer Gokul Staff build is available.") }
                            Button("Sign out", role: .destructive) { signOutConfirmation = true }
                        }
                    }
                }
                .safeAreaInset(edge: .bottom) {
                    if !credential.isEmpty {
                        WorkspaceTabBar(titles: ["Orders", "Pickups", "Profile"], icons: ["square.grid.2x2", "shippingbox", "person.crop.circle"],
                                        selection: $tab, accent: accent)
                    }
                }
                .navigationTitle("Gokul Staff")
                .navigationBarTitleDisplayMode(.inline)
                .tint(accent)
            } else {
                Text("Staff queue").accessibilityAddTraits(.isHeader)
            }
        }
        .onChange(of: scenePhase) { phase in
            if phase != .active { resetQueue(); handover = nil; pickupCode = ""; pickupExpiry = nil; olderRiderCode = ""; proofGeneration = UUID(); orderDetail = nil }
        }
        .sheet(item: $orderDetail) { detail in
            NavigationStack {
                Form {
                    Section("Order") {
                        Text(detail.paid ? "Paid" : "Payment unavailable")
                        Text(detail.fulfillment.capitalized)
                        Text(detail.total.formatted(.currency(code: "INR")))
                        if let prepare = detail.prepareBy { Text("Prepare by \(prepare) IST") }
                        if let window = detail.window { Text("Delivery window \(window) IST") }
                    }
                    Section("Items") {
                        ForEach(detail.items.indices, id: \.self) { index in
                            let item = detail.items[index]
                            Text("\(item.quantity) × \(item.name)")
                        }
                    }
                }
                .navigationTitle(detail.number)
                .toolbar { Button("Close") { orderDetail = nil } }
            }
        }
        .sheet(item: $handover) { trip in
            NavigationStack {
                Form {
                    Section("Match package labels") {
                        ForEach(trip.stops) { stop in
                            Toggle(stop.orderNumber, isOn: Binding(
                                get: { labels.contains(stop.orderId) },
                                set: { selected in
                                    pickupCode = ""
                                    pickupExpiry = nil
                                    proofGeneration = UUID()
                                    if selected { labels.insert(stop.orderId) } else { labels.remove(stop.orderId) }
                                }
                            )).disabled(handingOver)
                        }
                    }
                    if !pickupCode.isEmpty, let expiry = pickupExpiry {
                        TimelineView(.periodic(from: .now, by: 1)) { context in
                            let remaining = max(0, Int(ceil(expiry.timeIntervalSince(context.date))))
                            if remaining > 0 {
                                Text(pickupCode).font(.system(size: 34, weight: .bold, design: .monospaced))
                                    .privacySensitive()
                                Text("Give this code to the assigned rider in person. Expires in \(remaining / 60):" + String(format: "%02d", remaining % 60))
                            } else {
                                Text("Pickup code expired. Generate a new code.")
                            }
                        }
                    }
                    Section("Rider using older app?") {
                        SecureField("Six-digit code from rider", text: $olderRiderCode)
                            .keyboardType(.numberPad).disabled(handingOver)
                        Button("Confirm using rider's code") { Task { await confirmLegacyHandover(trip) } }
                            .disabled(handingOver || labels.count != trip.stops.count || olderRiderCode.range(of: "^[0-9]{6}$", options: .regularExpression) == nil)
                    }
                    Button("Generate pickup code") { Task { await confirmHandover(trip) } }
                        .buttonStyle(.borderedProminent)
                        .disabled(handingOver || labels.count != trip.stops.count)
                    Text("The rider confirms collection using the code.").font(.footnote)
                    if status.hasPrefix("Could not generate") || status.hasPrefix("Code unavailable") || status.hasPrefix("Pickup not confirmed") {
                        Text(status).foregroundStyle(.secondary).font(.footnote)
                    }
                }
                .navigationTitle("Hand over to \(trip.rider)")
                .toolbar { Button("Cancel") { handover = nil; pickupCode = ""; pickupExpiry = nil; olderRiderCode = ""; proofGeneration = UUID() } }
            }
        }
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            if !DeviceAccess.read().isEmpty {
                await push.sync()
                updateAvailable = await DeviceAPI.updateAvailable()
            }
            while !Task.isCancelled {
                if request == nil && !DeviceAccess.read().isEmpty { loadQueue() }
                try? await Task.sleep(for: .seconds(12))
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .staffAlertStatus)) { event in
            if let value = event.object as? String { alertStatus = value }
        }
        .onReceive(NotificationCenter.default.publisher(for: .staffOpenQueue)) { _ in
            if request == nil && scenePhase == .active { loadQueue() }
        }
        .confirmationDialog("Sign out of this device?", isPresented: $signOutConfirmation, titleVisibility: .visible) {
            Button("Sign out", role: .destructive, action: signOut)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("A supervisor must approve this device again.")
        }
        .alert("Decline paid order", isPresented: Binding(
            get: { declineOrder != nil }, set: { if !$0 { declineOrder = nil } }
        )) {
            TextField("Reason for the customer", text: $declineReason)
            Button("Back", role: .cancel) { declineOrder = nil }
            Button("Decline and refund", role: .destructive) {
                if let order = declineOrder {
                    let reason = declineReason.trimmingCharacters(in: .whitespacesAndNewlines)
                    if reason.isEmpty || reason.count > 240 { status = "Enter a reason of up to 240 characters." }
                    else { submit(order, "DECLINE", reason) }
                }
                declineOrder = nil
            }
            .disabled(declineReason.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || declineReason.count > 240)
        } message: { Text("The customer will receive this reason. A full refund will be requested.") }
    }

    private func loadDetail(_ order: String) async {
        let token = credential
        guard !token.isEmpty, token == DeviceAccess.read() else { return }
        do {
            let data = try await DeviceAPI.request("staff/order-acceptance/\(order)/details", token: token)
            guard token == DeviceAccess.read(), scenePhase == .active, tab == "Orders" else { return }
            orderDetail = try JSONDecoder().decode(OrderDetail.self, from: data)
        } catch {
            if token == DeviceAccess.read() { status = "Order details unavailable. Retry from the queue." }
        }
    }

    private func confirmHandover(_ trip: PickupTrip) async {
        let token = credential
        guard !handingOver, !token.isEmpty, token == DeviceAccess.read(),
              labels.count == trip.stops.count, handover?.id == trip.id else { return }
        let generation = UUID()
        proofGeneration = generation
        pickupCode = ""; pickupExpiry = nil
        handingOver = true
        defer { handingOver = false }
        do {
            let data = try await DeviceAPI.request("staff/trips/\(trip.id)/pickup-code", method: "POST", token: token,
                                                   body: [:], orderNumbers: trip.stops.map(\.orderNumber))
            struct Proof: Decodable { let code: String?; let expiresAt: String }
            let proof = try JSONDecoder().decode(Proof.self, from: data)
            guard token == DeviceAccess.read(), scenePhase == .active, handover?.id == trip.id,
                  generation == proofGeneration else { return }
            let formatter = ISO8601DateFormatter()
            formatter.formatOptions.insert(.withFractionalSeconds)
            pickupExpiry = formatter.date(from: proof.expiresAt) ?? ISO8601DateFormatter().date(from: proof.expiresAt)
            pickupCode = pickupExpiry.map { $0 > Date() } == true ? proof.code ?? "" : ""
            if pickupCode.isEmpty { status = "Code unavailable. If the rider is showing a code, enter it; otherwise wait for expiry." }
        } catch {
            guard token == DeviceAccess.read(), scenePhase == .active, handover?.id == trip.id else { return }
            pickupCode = ""
            status = "Could not generate pickup code. Refresh the trip before retrying."
        }
    }

    private func confirmLegacyHandover(_ trip: PickupTrip) async {
        let token = credential
        let entered = olderRiderCode
        guard !handingOver, !token.isEmpty, token == DeviceAccess.read(), handover?.id == trip.id,
              labels.count == trip.stops.count, entered.range(of: "^[0-9]{6}$", options: .regularExpression) != nil else { return }
        handingOver = true
        defer { handingOver = false }
        proofGeneration = UUID()
        olderRiderCode = ""; pickupCode = ""; pickupExpiry = nil
        do {
            _ = try await DeviceAPI.request("staff/trips/\(trip.id)/dispatch", method: "POST", token: token,
                                            body: ["code": entered], orderNumbers: trip.stops.map(\.orderNumber))
            guard token == DeviceAccess.read(), scenePhase == .active, handover?.id == trip.id else { return }
            handover = nil
            status = "Pickup confirmed."
            if request == nil { loadQueue() }
        } catch {
            guard token == DeviceAccess.read(), scenePhase == .active, handover?.id == trip.id else { return }
            status = "Pickup not confirmed. Refresh and check the rider code before handing over."
        }
    }

    private func signIn() {
        guard request == nil else { return }
        guard !username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !password.isEmpty else {
            status = "Enter your username and device password."
            return
        }
        let name = username
        let secret = password
        status = "Signing in…"
        request = Task {
            do {
                let token = try await DeviceAPI.signIn(role: "staff", username: name, password: secret)
                guard !Task.isCancelled, scenePhase == .active else { return }
                DeviceAccess.save(token)
                credential = token
                password = ""
                Task { await push.sync() }
                request = nil
                loadQueue()
            } catch {
                guard !Task.isCancelled, scenePhase == .active else { return }
                if let failure = error as? DeviceAPI.Failure, [400, 401, 403].contains(failure.status) {
                    status = "The username or device password is incorrect. Check the details from your supervisor."
                } else {
                    status = "Could not sign in. Check your connection and try again."
                }
                request = nil
            }
        }
    }

    private func resetQueue() {
        request?.cancel()
        request = nil
        queue = nil
        pickupTrips = []
        status = Self.credentialPrompt
    }

    private func openQueuePage(_ page: Int, search: String) {
        guard request == nil else { return }
        activeSearch = String(search.trimmingCharacters(in: .whitespacesAndNewlines).prefix(40))
        queuePage = max(0, page)
        if queuePage == 0 { queueCursors = [:] }
        queue = nil
        loadQueue()
    }

    private func loadQueue() {
        guard request == nil else { return }
        let enteredCredential = credential
        let token = enteredCredential.trimmingCharacters(in: .whitespacesAndNewlines)
        guard token.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil else {
            status = "Enter a valid staff device credential."
            return
        }
        let requestedPage = queuePage
        let revision = queueCursors[requestedPage]
        let search = activeSearch
        let scope = search.isEmpty ? queueScope : "all"
        if queue == nil { status = "Checking your assigned branch…" }
        request = Task {
            do {
                let result = try await StaffQueue.load(token: token, page: requestedPage, search: search, revision: revision, scope: scope)
                guard !Task.isCancelled, credential == enteredCredential else { return }
                if token != DeviceAccess.read() {
                    DeviceAccess.save(token)
                    Task { await push.sync() }
                }
                await push.clearResolved(result.resolvedNotificationIds ?? [])
                guard !Task.isCancelled, credential == enteredCredential, token == DeviceAccess.read() else { return }
                queue = result
                queuePage = result.page ?? 0
                queueCursors[queuePage + 1] = result.revision
                do {
                    let data = try await DeviceAPI.request("staff/trips", token: token)
                    let pickups = try JSONDecoder().decode(PickupList.self, from: data)
                    guard !Task.isCancelled, credential == enteredCredential else { return }
                    pickupTrips = pickups.trips
                } catch let failure as DeviceAPI.Failure where failure.status == 401 {
                    throw failure
                } catch {
                    guard !Task.isCancelled, credential == enteredCredential else { return }
                    pickupTrips = []
                }
                guard !Task.isCancelled,credential==enteredCredential else{return}
                for order in result.orders where order.state != "PENDING" { attempts.removeValue(forKey: order.id) }
                status = result.orders.isEmpty
                    ? (search.isEmpty ? (scope == "handled" ? "No handled orders." : "No orders need a reply.") : "No orders match that number.")
                    : "\(result.total ?? result.orders.count) orders"
                if result.restarted == true { status += "\nOrders changed. Back to the first page." }
            } catch {
                guard !Task.isCancelled, credential == enteredCredential else { return }
                queue = nil
                if let failure = error as? DeviceAPI.Failure, [401, 403].contains(failure.status) {
                    expireSession()
                } else {
                    status = "Could not refresh the queue. Check your connection and retry."
                }
            }
            request = nil
        }
    }

    private func submit(_ order: String, _ action: String, _ reason: String) {
        let token = DeviceAccess.read()
        guard request == nil, !token.isEmpty,
              order.range(of: "^[A-Za-z0-9_-]+$", options: .regularExpression) != nil else { return }
        let attempt = attempts[order] ?? Attempt(action: action, reason: reason)
        attempts[order] = attempt
        let path = "staff/order-acceptance/" + order
        status = "Checking the server’s decision…"
        request = Task {
            defer { if !Task.isCancelled { request = nil } }
            do {
                let result: StaffQueue.Decision
                do {
                    let data = try await DeviceAPI.request(path + "/decision", method: "POST", token: token,
                        body: ["action": attempt.action, "reason": attempt.reason], key: attempt.id)
                    result = try JSONDecoder().decode(StaffQueue.Decision.self, from: data)
                } catch let failure as DeviceAPI.Failure where failure.status == 401 {
                    throw failure
                } catch let failure as DeviceAPI.Failure
                    where failure.status < 500 && ![408, 429].contains(failure.status) {
                    guard !Task.isCancelled, token == DeviceAccess.read() else { return }
                    attempts.removeValue(forKey: order)
                    status = "Decision rejected. Refresh to check current order state and branch access."
                    return
                } catch {
                    let data = try await DeviceAPI.request(path, token: token)
                    result = try JSONDecoder().decode(StaffQueue.Decision.self, from: data)
                }
                guard !Task.isCancelled, token == DeviceAccess.read() else { return }
                if result.state != "PENDING" {
                    await push.clearResolved(result.resolvedNotificationIds ?? [])
                    guard !Task.isCancelled, token == DeviceAccess.read() else { return }
                    attempts.removeValue(forKey: order)
                    if let queue {
                        self.queue = StaffQueue(branchId: queue.branchId, orders: queue.orders.map { $0.id == order ? result : $0 }, page: queue.page, total: queue.total, revision: queue.revision, restarted: queue.restarted, summaries: queue.summaries, resolvedNotificationIds: queue.resolvedNotificationIds)
                    }
                    status = "Server decision: \(result.state.capitalized)"
                } else {
                    status = "Decision still pending. Check or retry the same request."
                }
            } catch {
                guard !Task.isCancelled, token == DeviceAccess.read() else { return }
                if let failure = error as? DeviceAPI.Failure, failure.status == 401 {
                    expireSession()
                } else {
                    status = "Response uncertain. Check or retry the same request."
                }
            }
        }
    }

    private func expireSession() {
        queue = nil
        pickupTrips = []
        DeviceAccess.clear()
        credential = ""
        orderSearch = ""
        activeSearch = ""
        queueScope = "pending"
        tab = "Orders"
        queuePage = 0
        queueCursors = [:]
        alertStatus = ""
        updateAvailable = false
        declineOrder = nil
        attempts = [:]
        UNUserNotificationCenter.current().removeAllDeliveredNotifications()
        status = "Your device session expired or lost access. Ask your supervisor to approve it again."
    }

    private func signOut() {
        let token = DeviceAccess.read()
        resetQueue()
        DeviceAccess.clear()
        credential = ""
        orderSearch = ""
        activeSearch = ""
        queueScope = "pending"
        tab = "Orders"
        queuePage = 0
        queueCursors = [:]
        attempts = [:]
        alertStatus = ""
        status = "Signed out on this device. If offline, ask your supervisor to revoke it."
        UNUserNotificationCenter.current().removeAllDeliveredNotifications()
        if !token.isEmpty { Task { _ = try? await DeviceAPI.request("staff/session", method: "DELETE", token: token) } }
    }

    private func pushAction(test: Bool) async {
        let token = DeviceAccess.read()
        guard !token.isEmpty else { return }
        let settings=await UNUserNotificationCenter.current().notificationSettings()
        if settings.authorizationStatus == .denied || settings.soundSetting != .enabled {
            alertStatus="Notifications or sound are disabled. Check iPhone Settings."
            await push.sync()
            return
        }
        let result: String
        do {
            if test {
                _ = try await DeviceAPI.request("staff/push/test", method: "POST", token: token)
                result = "Test queued. Listen for the sound on this phone."
            } else {
                let data = try await DeviceAPI.request("staff/push", token: token)
                struct Health: Decodable { let registered: Bool; let configured: Bool; let testState: String? }
                let health = try JSONDecoder().decode(Health.self, from: data)
                if !health.registered {
                    result = "This phone is not registered. Select Enable staff alerts."
                } else if !health.configured {
                    result = "Alerts are registered on this phone. Ask your supervisor to finish server setup."
                } else {
                    result = "Alert health: \(health.testState?.capitalized ?? "ready for a test")"
                }
            }
        } catch let error as DeviceAPI.Failure {
            switch error.status {
            case 409: result = "Test unavailable. Check alert status to see what needs setup."
            case 429: result = "A test was just sent. Wait 30 seconds before trying again."
            case 401, 403: result = "Device access expired. Sign in again to use alerts."
            default: result = "Alert service is temporarily unavailable. Try again shortly."
            }
        } catch {
            result = "Could not reach the alert service. Check the connection and retry."
        }
        if token == DeviceAccess.read() { alertStatus = result }
    }
}

private struct StaffQueue: Decodable {
    let branchId: Int64
    let orders: [Decision]
    let page: Int?
    let total: Int?
    let revision: String?
    let restarted: Bool?
    let summaries: [String: Summary]?
    let resolvedNotificationIds: [String]?
    struct Summary: Decodable { let fulfillment: String; let total: Decimal; let items: Int }
    static let pageSize = 25

    struct Decision: Decodable, Identifiable {
        let orderNumber: String
        let state: String
        let deadline: String
        let handler: String?
        let resolvedNotificationIds: [String]?

        var id: String { orderNumber }

        var responseDeadline: String? {
            let iso = ISO8601DateFormatter()
            iso.formatOptions.insert(.withFractionalSeconds)
            let date = iso.date(from: deadline) ?? ISO8601DateFormatter().date(from: deadline)
            guard let date else { return nil }
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_IN")
            formatter.timeZone = TimeZone(identifier: "Asia/Kolkata")
            formatter.dateFormat = "d MMM, h:mm a 'IST'"
            return formatter.string(from: date)
        }
    }

    static func load(token: String, page: Int, search: String, revision: String?, scope: String) async throws -> StaffQueue {
        let data = try await DeviceAPI.request("staff/order-acceptance", token: token, query: [
            URLQueryItem(name: "page", value: String(page)),
            URLQueryItem(name: "query", value: search),
            URLQueryItem(name: "revision", value: revision),
            URLQueryItem(name: "scope", value: scope)
        ])
        return try JSONDecoder().decode(StaffQueue.self, from: data)
    }
}
