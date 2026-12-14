import SwiftUI
import CoreLocation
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
        let jobs: [Job]
    }

    private struct Job: Decodable, Identifiable {
        let orderNumber: String
        let state: String
        var id: String { orderNumber }
    }

    private struct TripList: Decodable { let trips: [Trip] }
    private struct Trip: Decodable, Identifiable {
        let id: String
        let state: String
        let departure: Int64
        let expiresAt: Int64
        let revisionOf: String?
        let metres: Int64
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
        var id: Int64 { orderId }
    }
    @StateObject private var position = RiderPosition()
    @State private var trips: [Trip] = []
    @State private var confirm: (trip: String, order: Int64)?
    @State private var deliveryCode = ""
    private let accent = Color(red: 0.48, green: 0.09, blue: 0.15)

    @Environment(\.scenePhase) private var phase
    @State private var token = DeviceAccess.read()
    @State private var workspace: Workspace?
    @State private var busy = false
    @State private var revision = 0
    @State private var status = "Enter the credential approved by your branch supervisor."
    @State private var updateAvailable = false
    @State private var lastUpdateCheck=Date.distantPast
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
                                if value != DeviceAccess.read() {
                                    let old = DeviceAccess.read()
                                    DeviceAccess.clear(); workspace = nil; trips = []; activeShift = false
                                    position.stop()
                                    if !old.isEmpty { Task { _ = try? await DeviceAPI.request("rider/session", method: "DELETE", token: old) } }
                                }
                            }
                        Button("Sign in / Refresh") { Task { await refresh() } }.disabled(busy)
                        if workspace != nil || !DeviceAccess.read().isEmpty {
                            Button("Sign out", role: .destructive, action: signOut)
                        }
                        Text(status).foregroundStyle(.secondary)
                        Link("App installation & updates",destination:URL(string:"https://dev.gokulsweets.in/downloads/apps")!)
                        if updateAvailable { Text("A newer Gokul Rider build is available.") }
                    }
                    if let workspace {
                        Section("\(workspace.name) · Branch \(workspace.branchId)") {
                            Text(workspace.shift.replacingOccurrences(of: "_", with: " ").capitalized)
                            Button("Enable location for matching") { position.enable() }
                            Button("Enable delivery alerts") { Task { status=await push.enable() } }
                            Text(push.health).font(.footnote).foregroundStyle(.secondary)
                            Button("Start shift") { Task { await refresh("ACTIVE") } }.disabled(busy)
                            Button("Pause shift") { Task { await refresh("PAUSED") } }.disabled(busy)
                            Button("End shift") { Task { await refresh("OFF_DUTY") } }.disabled(busy)
                        }
                        ForEach(trips) { trip in
                            Section {
                                VStack(alignment: .leading, spacing: 8) {
                                    Text("\(trip.stops.count) stops · \(trip.state.replacingOccurrences(of: "_", with: " ").capitalized)")
                                        .font(.title2.bold()).foregroundStyle(accent)
                                    Text(String(format: "%.1f km · Pickup %@", Double(trip.metres)/1000, ist(trip.departure)))
                                        .foregroundStyle(.secondary)
                                    if let payout=trip.payout {Text(String(format:"Estimated payout ₹%.0f",payout)).font(.headline)}
                                }
                                ForEach(trip.stops) { stop in
                                    HStack(alignment: .top, spacing: 12) {
                                        Text("\(stop.sequence)").font(.headline).foregroundStyle(.white)
                                            .frame(width: 32,height: 32).background(accent).clipShape(Circle())
                                        VStack(alignment: .leading,spacing: 5) {
                                            Text(stop.orderNumber).font(.headline)
                                            Text(stop.address).foregroundStyle(.secondary)
                                            Text("\(stop.state.replacingOccurrences(of: "_", with:" ").capitalized) · ETA \(ist(stop.eta))").font(.footnote)
                                            if trip.state == "IN_PROGRESS" && stop.state == "OUT_FOR_DELIVERY" {
                                                Button("Confirm delivered") { deliveryCode="";confirm = (trip.id, stop.orderId) }.disabled(busy)
                                            }
                                        }
                                    }
                                }
                                if trip.state == "OFFERED" {
                                    if trip.revisionOf != nil {Text("Revised offer — review stops and payout. Declining keeps your accepted trip.").font(.headline)}
                                    TimelineView(.periodic(from: .now, by: 1)) { context in Text("Respond within \(max(0,trip.expiresAt-Int64(context.date.timeIntervalSince1970))) seconds").font(.footnote) }
                                    Button("Accept trip") { Task { await tripAction("rider/trips/\(trip.id)/decision",body:["accept":"true"]) } }
                                        .buttonStyle(.borderedProminent).disabled(busy)
                                    Button("Decline trip",role:.destructive) { Task { await tripAction("rider/trips/\(trip.id)/decision",body:["accept":"false"]) } }.disabled(busy)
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
                }
                .navigationTitle("Rider workspace")
                .tint(accent)
            } else {
                Text("Gokul Rider").accessibilityAddTraits(.isHeader)
            }
        }
        .alert("Confirm customer handover",isPresented:Binding(get:{confirm != nil},set:{if !$0 {confirm=nil;deliveryCode=""}})) {
            TextField("4-digit delivery code",text:$deliveryCode).keyboardType(.numberPad)
            Button("Confirm") {
                if let stop=confirm, deliveryCode.range(of:"^[0-9]{4}$",options:.regularExpression) != nil {
                    let code=deliveryCode
                    Task {await tripAction("rider/trips/\(stop.trip)/stops/\(stop.order)/complete",body:["code":code])}
                } else {status="Enter the customer's four-digit delivery code."}
                confirm=nil;deliveryCode=""
            }
            Button("Cancel",role:.cancel){confirm=nil;deliveryCode=""}
        } message: {Text("Ask for the customer's private code only after all items have been handed over.")}
        .task(id: phase) {
            guard phase == .active else { revision += 1; workspace = nil; trips = []; return }
            while !Task.isCancelled {
                if !DeviceAccess.read().isEmpty { await refresh(activeShift ? "HEARTBEAT" : nil) }
                try? await Task.sleep(for: .seconds(8))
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
                if command == "PAUSED" || command == "OFF_DUTY" {position.stop()}
                _ = try await DeviceAPI.request("rider/shift", method: "POST", token: entered, body: ["state": command])
            }
            let data = try await DeviceAPI.request("rider/workspace", token: entered)
            let result = try JSONDecoder().decode(Workspace.self, from: data)
            guard !Task.isCancelled, phase == .active, revision == requestRevision,
                  token.trimmingCharacters(in: .whitespacesAndNewlines) == entered else { return }
            if entered != DeviceAccess.read() { DeviceAccess.save(entered) }
            workspace = result
            if Date().timeIntervalSince(lastPushSync)>60 {lastPushSync=Date();Task{await push.sync()}}
            activeShift = result.shift == "ACTIVE"
            if activeShift {
                position.start(token:entered)
            } else { position.stop() }
            if let tripData=try? await DeviceAPI.request("rider/trips",token:entered),
               let live=try? JSONDecoder().decode(TripList.self,from:tripData),
               !Task.isCancelled,phase == .active,revision == requestRevision,entered == DeviceAccess.read() {
                trips=live.trips
            } else {trips=[]}
            status = "Device approved"
            if Date().timeIntervalSince(lastUpdateCheck)>300 {lastUpdateCheck=Date();updateAvailable = await DeviceAPI.updateAvailable() }
        } catch {
            guard !Task.isCancelled, phase == .active, revision == requestRevision,
                  token.trimmingCharacters(in: .whitespacesAndNewlines) == entered else { return }
            workspace = nil
            trips = []
            if let failure = error as? DeviceAPI.Failure, [401,403].contains(failure.status) {
                DeviceAccess.clear()
                token = ""
                activeShift = false
                position.stop()
                status = "Device access expired or was revoked. Ask your supervisor to reapprove it."
            } else {
                status = "Could not confirm your shift. Reconnect and refresh before taking a job."
            }
        }
    }

    private func ist(_ seconds:Int64)->String {
        let formatter=DateFormatter();formatter.timeZone=TimeZone(identifier:"Asia/Kolkata");formatter.dateFormat="h:mm a 'IST'"
        return formatter.string(from:Date(timeIntervalSince1970:Double(seconds)))
    }

    private func tripAction(_ path:String,body:[String:String]?=nil) async {
        let old=DeviceAccess.read()
        guard !busy,!old.isEmpty else{return}
        busy=true
        do {_ = try await DeviceAPI.request(path,method:"POST",token:old,body:body)}
        catch let failure as DeviceAPI.Failure {status=path.hasSuffix("/complete") && [400,409].contains(failure.status) ? "Delivery not confirmed. Check the code and delivery window, or contact your supervisor." : "Trip changed. Refresh to check its state."}
        catch {status="Could not confirm the trip response. Refresh its current state."}
        busy=false
        if old==DeviceAccess.read() {await refresh()}
    }

    private func signOut() {
        let old = DeviceAccess.read()
        revision += 1
        DeviceAccess.clear()
        UNUserNotificationCenter.current().removeAllDeliveredNotifications()
        lastPushSync=Date.distantPast
        token = ""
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
    private var token:String?
    private var lastSent=Date.distantPast
    private var sending=false
    override init(){
        super.init()
        manager.delegate=self
        manager.desiredAccuracy=kCLLocationAccuracyHundredMeters
        manager.distanceFilter=kCLDistanceFilterNone
        manager.pausesLocationUpdatesAutomatically=false
        manager.showsBackgroundLocationIndicator=true
    }
    func enable(){manager.requestWhenInUseAuthorization()}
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
