import ExpoModulesCore
import Security

// flutter_secure_storage_darwin 0.4.3 defaults: generic passwords under this service, the key as the account, plain
// UTF-8 data, the app's default access group (the 1.6.x app declared none, and neither may this app).
private let service = "flutter_secure_storage_service"

/// The keychain refused the read, typically `errSecInteractionNotAllowed` while the phone is locked (a launch from a
/// push). Not "signed out": the caller tries again on the next foreground.
final class KeychainUnavailableException: GenericException<Int32> {
  override var reason: String {
    "keychain read failed with status \(param)"
  }
}

public class LegacySessionModule: Module {
  public func definition() -> ModuleDefinition {
    Name("LegacySession")

    AsyncFunction("read") { (keys: [String]) -> [String: String] in
      var out: [String: String] = [:]
      for key in keys {
        if let value = try readItem(key) {
          out[key] = value
        }
      }
      return out
    }

    AsyncFunction("remove") { (keys: [String]) in
      for key in keys {
        SecItemDelete(query(key) as CFDictionary)
      }
    }

    // Android only; iOS has no notification channels.
    AsyncFunction("ensureChannel") { (_: String, _: String) in }
  }

  private func query(_ key: String) -> [CFString: Any] {
    [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: key]
  }

  private func readItem(_ key: String) throws -> String? {
    var q = query(key)
    q[kSecReturnData] = true
    q[kSecMatchLimit] = kSecMatchLimitOne
    var out: CFTypeRef?
    let status = SecItemCopyMatching(q as CFDictionary, &out)
    if status == errSecItemNotFound {
      return nil
    }
    guard status == errSecSuccess, let data = out as? Data else {
      throw KeychainUnavailableException(status)
    }
    return String(data: data, encoding: .utf8)
  }
}
