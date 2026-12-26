import SwiftUI
import BrdzaiKit

struct SettingsView: View {
    @Environment(AppSettings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    @State private var status: String?
    @State private var busy = false
    @State private var username = ""
    @State private var password = ""

    var body: some View {
        @Bindable var settings = settings
        Form {
            Section("Server") {
                TextField("Address", text: $settings.serverURL, prompt: Text("https://brdzai.example.com"))
                    .textContentType(.URL)
                    .autocorrectionDisabled()
                    #if os(iOS)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    #endif
                    .onSubmit { if settings.isSignedIn { Task { await check() } } }
            }
            Section("Account") {
                if settings.isSignedIn {
                    Text(settings.username.isEmpty ? "Signed in." : "Signed in as \(settings.username).")
                    Button(busy ? "Checking…" : "Check connection") { Task { await check() } }
                        .disabled(busy || settings.url == nil)
                    Button("Sign out", role: .destructive) { Task { await signOut() } }
                        .disabled(busy)
                } else {
                    TextField("Username", text: $username)
                        .textContentType(.username)
                        .autocorrectionDisabled()
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        #endif
                    SecureField("Password", text: $password)
                        .textContentType(.password)
                        .onSubmit(submit)
                    Button(busy ? "Signing in…" : "Sign in", action: submit)
                        .disabled(busy || username.trimmingCharacters(in: .whitespaces).isEmpty || password.isEmpty)
                }
                if let status {
                    Text(status).font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
            }
            Section("Credits") {
                Text("Movie and TV data and posters: The Movie Database (TMDB), themoviedb.org. Not endorsed or certified by TMDB.")
                Text("Book data and covers: Open Library, openlibrary.org.")
            }
            .font(.footnote)
            .foregroundStyle(.secondary)
        }
        .formStyle(.grouped)
    }

    /** Sign in; on iPhone, close Settings once signed in. */
    private func submit() {
        let name = username.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty, !password.isEmpty, !busy else { return }
        Task {
            busy = true
            defer { busy = false }
            do {
                try await settings.signIn(username: name, password: password)
                password = ""
                status = nil
                #if os(iOS)
                dismiss()
                #endif
            } catch {
                status = error.localizedDescription
            }
        }
    }

    private func signOut() async {
        busy = true
        defer { busy = false }
        await settings.signOut()
        status = "Signed out."
    }

    private func check() async {
        guard let client = settings.client(), !busy else { return }
        busy = true
        defer { busy = false }
        do {
            let who = try await client.me()
            status = "Connected as \(who)."
        } catch {
            status = error.localizedDescription
        }
    }
}
