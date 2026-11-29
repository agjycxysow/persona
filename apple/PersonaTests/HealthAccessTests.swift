import Foundation
import HealthKit
import Testing
@testable import Persona

/// Whether the Health tools are offered to the hub. The "asked" flag lives in UserDefaults, which a reinstall or a
/// restore empties; HealthKit keeps its own answers. With only the flag, a lost flag dropped every health tool from
/// `register_phone` and the hub answered "not connected" for an iPhone that was open (2026-11-28 report).
/// Every test is synchronous on the main actor, so the flag it changes is back before another test reads it.
@MainActor
struct HealthAccessTests {
    private let askedKey = "phoneAuth.health.asked"

    /// Runs body with the flag removed, HealthKit's answer replaced and the Health source on, then puts all back.
    private func withLostFlag(healthKitAsked: Bool, _ body: () -> Void) {
        let flag = UserDefaults.standard.object(forKey: askedKey)
        let probe = HealthAccess.askedByHealthKit
        let enabled = PhoneDataSource.health.isEnabled
        defer {
            if let flag { UserDefaults.standard.set(flag, forKey: askedKey) } else { UserDefaults.standard.removeObject(forKey: askedKey) }
            HealthAccess.askedByHealthKit = probe
            PhoneDataSource.health.isEnabled = enabled
        }
        UserDefaults.standard.removeObject(forKey: askedKey)
        HealthAccess.askedByHealthKit = { healthKitAsked }
        PhoneDataSource.health.isEnabled = true
        body()
    }

    @Test func healthKitsAnswerRestoresALostFlag() {
        guard HKHealthStore.isHealthDataAvailable() else { return } // no Health on this device: .notNeeded
        withLostFlag(healthKitAsked: true) {
            #expect(HealthAccess.cachedStatus() == .granted)
            #expect(UserDefaults.standard.bool(forKey: askedKey), "the flag is remembered again")
            #expect(PhoneDataSource.health.isActive)
            let names = Set(PhoneToolRegistry.enabledSpecs().map(\.name))
            #expect(names.contains("phone_health_summary"))
            #expect(names.contains("phone_workouts_recent"))
            #expect(names.contains("phone_device_info"))
        }
    }

    @Test func neverAskedStaysNotDeterminedAndUnoffered() {
        guard HKHealthStore.isHealthDataAvailable() else { return }
        withLostFlag(healthKitAsked: false) {
            #expect(HealthAccess.cachedStatus() == .notDetermined)
            #expect(!UserDefaults.standard.bool(forKey: askedKey))
            #expect(!PhoneDataSource.health.isActive, "Health asks only from Settings: nothing to offer before it")
            #expect(!PhoneToolRegistry.enabledSpecs().contains { $0.name == "phone_health_summary" })
            #expect(throws: ToolFailure.self) { try HealthAccess.requireAccess() }
        }
    }

    @Test func theFlagAloneStillGrants() {
        guard HKHealthStore.isHealthDataAvailable() else { return }
        withLostFlag(healthKitAsked: false) {
            UserDefaults.standard.set(true, forKey: askedKey)
            #expect(HealthAccess.cachedStatus() == .granted)
        }
    }

    @Test func theHealthSwitchStillDecides() {
        guard HKHealthStore.isHealthDataAvailable() else { return }
        withLostFlag(healthKitAsked: true) {
            PhoneDataSource.health.isEnabled = false
            #expect(!PhoneToolRegistry.enabledSpecs().contains { $0.name == "phone_health_summary" })
        }
    }
}
