import UIKit
import UserNotifications

/// Opt-in APNs registration and presentation for generic paid-order alerts.
@MainActor
final class StaffPush: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    private var registeredToken: String?
    private let resolved = ResolvedAlerts(key: "gokul-staff-resolved-alerts")

    func clearResolved(_ ids: [String]) async {
        let valid = resolved.record(ids)
        let center = UNUserNotificationCenter.current()
        let notifications = await center.deliveredNotifications()
        center.removeDeliveredNotifications(withIdentifiers: notifications.filter {
            let content = $0.request.content
            guard ["orders", "escalations"].contains(content.categoryIdentifier) else { return false }
            let id = (content.userInfo["id"] as? String)?.lowercased()
            let expiry = (content.userInfo["expiresAt"] as? NSNumber)?.doubleValue
            return id.map { valid.contains($0) || resolved.contains($0) } == true || expiry.map { $0 <= Date().timeIntervalSince1970 } == true
        }.map { $0.request.identifier })
    }

    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        center.setNotificationCategories([
            UNNotificationCategory(identifier: "orders", actions: [], intentIdentifiers: []),
            UNNotificationCategory(identifier: "escalations", actions: [], intentIdentifiers: [])
        ])
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        registeredToken = deviceToken.map { String(format: "%02x", $0) }.joined()
        Task { await sync() }
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        NotificationCenter.default.post(name: .staffAlertStatus, object: "APNs registration failed. Check the signed build and notification settings.")
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter,
                                willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        guard !DeviceAccess.read().isEmpty,
              let expiry = notification.request.content.userInfo["expiresAt"] as? NSNumber,
              expiry.doubleValue > Date().timeIntervalSince1970 else { return [] }
        if let id = notification.request.content.userInfo["id"] as? String,
           resolved.contains(id) { return [] }
        return [.banner, .list, .sound]
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        if response.notification.request.content.userInfo["route"] as? String == "queue" {
            NotificationCenter.default.post(name: .staffOpenQueue, object: nil)
        }
    }

    func enable() async -> String {
        guard !DeviceAccess.read().isEmpty else { return "Sign in before enabling alerts." }
        do {
            let allowed = try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])
            guard allowed else { return "Alerts are disabled. Open iPhone Settings to allow Gokul Staff notifications." }
            UIApplication.shared.registerForRemoteNotifications()
            return "Registering this phone. Check alert health, then send a test."
        } catch {
            return "Could not request notification access. Try again."
        }
    }

    func sync() async {
        let credential = DeviceAccess.read()
        guard !credential.isEmpty else { return }
        let authorization = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
        guard authorization == .authorized || authorization == .provisional || authorization == .ephemeral else {
            if !credential.isEmpty { _ = try? await DeviceAPI.request("staff/push", method: "DELETE", token: credential) }
            return
        }
        guard let registeredToken else {
            UIApplication.shared.registerForRemoteNotifications()
            return
        }
        do {
            _ = try await DeviceAPI.request("staff/push", method: "PUT", token: credential,
                body: ["platform": "IOS", "token": registeredToken])
            guard credential == DeviceAccess.read() else { return }
            NotificationCenter.default.post(name: .staffAlertStatus, object: "Alerts registered. Send a test to verify sound.")
        } catch {
            guard credential == DeviceAccess.read() else { return }
            NotificationCenter.default.post(name: .staffAlertStatus, object: "Could not register alerts. Try again.")
        }
    }
}

extension Notification.Name {
    static let staffAlertStatus = Notification.Name("gokul.staff.alert-status")
    static let staffOpenQueue = Notification.Name("gokul.staff.open-queue")
}
