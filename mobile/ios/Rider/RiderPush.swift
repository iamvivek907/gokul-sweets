import UIKit
import UserNotifications
import Combine

/// Registers generic rider offer notifications; tapping opens the authenticated workspace.
@MainActor
final class RiderPush: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate, ObservableObject {
    @Published private(set) var health="Delivery alerts: sign in to enable."
    @Published private(set) var openedOffer = 0
    private var providerToken: String?
    private let resolved = ResolvedAlerts(key: "gokul-rider-resolved-alerts")
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        center.setNotificationCategories([UNNotificationCategory(identifier:"rider_offers",actions:[],intentIdentifiers:[])])
        return true
    }
    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        providerToken=deviceToken.map {String(format:"%02x",$0)}.joined()
        Task { await sync() }
    }
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        let info=notification.request.content.userInfo
        // APNs enforces transport expiry. The workspace verifies live offer state on tap.
        guard !DeviceAccess.read().isEmpty, info["route"] as? String == "rider",
              notification.request.content.categoryIdentifier == "rider_offers",
              let expiry = info["expiresAt"] as? NSNumber,
              expiry.doubleValue > Date().timeIntervalSince1970 else { return [] }
        if let id = info["id"] as? String, resolved.contains(id) { return [] }
        return [.banner,.list,.sound]
    }
    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        guard response.actionIdentifier == UNNotificationDefaultActionIdentifier,
              response.notification.request.content.categoryIdentifier == "rider_offers",
              response.notification.request.content.userInfo["route"] as? String == "rider",
              !DeviceAccess.read().isEmpty else { return }
        // Load authenticated workspace state even when the offer in the alert has expired.
        openedOffer += 1
    }

    func clearOffer(_ id: String) async {
        await clearResolved([id])
    }

    func clearResolved(_ ids: [String]) async {
        let valid = resolved.record(ids)
        let center = UNUserNotificationCenter.current()
        let notifications = await center.deliveredNotifications()
        let now = Date().timeIntervalSince1970
        let identifiers = notifications.filter {
            guard $0.request.content.categoryIdentifier == "rider_offers" else { return false }
            let info = $0.request.content.userInfo
            let id = (info["id"] as? String)?.lowercased()
            let expiry = (info["expiresAt"] as? NSNumber)?.doubleValue
            return id.map { valid.contains($0) || resolved.contains($0) } == true || expiry.map { $0 <= now } == true
        }.map { $0.request.identifier }
        center.removeDeliveredNotifications(withIdentifiers: identifiers)
    }

    func enable() async -> String {
        guard !DeviceAccess.read().isEmpty else{return "Sign in before enabling delivery alerts."}
        do {
            guard try await UNUserNotificationCenter.current().requestAuthorization(options:[.alert,.sound,.badge]) else{return "Allow Gokul Rider notifications in iPhone Settings."}
            UIApplication.shared.registerForRemoteNotifications()
            return "Registering delivery alerts. Keep your shift and location current."
        } catch {return "Could not enable delivery alerts. Retry."}
    }
    func sync() async {
        let credential=DeviceAccess.read()
        guard !credential.isEmpty else{health="Delivery alerts: sign in to enable.";return}
        let permission=await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
        guard credential==DeviceAccess.read() else{return}
        guard [.authorized,.provisional,.ephemeral].contains(permission) else {
            _ = try? await DeviceAPI.request("rider/push",method:"DELETE",token:credential);health="Delivery alerts disabled. Allow notifications in Settings.";return
        }
        guard let providerToken else {UIApplication.shared.registerForRemoteNotifications();return}
        do {
            _ = try await DeviceAPI.request("rider/push",method:"PUT",token:credential,body:["platform":"IOS","token":providerToken])
            struct Health: Decodable {let registered:Bool;let configured:Bool}
            let data=try await DeviceAPI.request("rider/push",token:credential)
            let result=try JSONDecoder().decode(Health.self,from:data)
            guard credential==DeviceAccess.read() else{return}
            health=result.registered&&result.configured ? "Delivery alerts registered. Keep your shift and location current." : "Ask your supervisor to finish server alert setup. Keep the app open for offers."
        }catch{if credential==DeviceAccess.read(){health="Could not register delivery alerts. Retry or keep the app open."}}
    }
}
