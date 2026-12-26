import SwiftUI
import BrdzaiKit

@main
struct BrdzaiApp: App {
    @State private var settings: AppSettings
    @State private var store: ChatStore

    init() {
        let settings = AppSettings()
        _settings = State(initialValue: settings)
        _store = State(initialValue: ChatStore { settings.client() })
    }

    var body: some Scene {
        WindowGroup {
            ChatView()
                .environment(settings)
                .environment(store)
        }
        #if os(macOS)
        Settings {
            SettingsView()
                .environment(settings)
                .frame(width: 460)
                .padding()
        }
        #endif
    }
}
