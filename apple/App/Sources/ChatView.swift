import SwiftUI
import BrdzaiKit

struct ChatView: View {
    @Environment(AppSettings.self) private var settings
    @Environment(ChatStore.self) private var store
    @Environment(\.displayScale) private var displayScale
    @State private var draft = ""
    @State private var showSettings = false
    @FocusState private var inputFocused: Bool

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                transcript
                Divider()
                input
            }
            .navigationTitle("brdzai")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem {
                    Button { store.newConversation() } label: { Label("New conversation", systemImage: "square.and.pencil") }
                        .disabled(store.entries.isEmpty)
                }
                #if os(iOS)
                ToolbarItem {
                    Button { showSettings = true } label: { Label("Settings", systemImage: "gear") }
                }
                #endif
            }
            #if os(iOS)
            .sheet(isPresented: $showSettings) {
                NavigationStack {
                    SettingsView()
                        .navigationTitle("Settings")
                        .toolbar { Button("Done") { showSettings = false } }
                }
            }
            #endif
        }
        .onAppear {
            settings.imageSize = Int(CardView.imageHeight * displayScale)
            if !settings.isSetUp { showSettings = true }
        }
    }

    private var transcript: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 14) {
                    if store.entries.isEmpty {
                        Text("Type a title, a name, or an IMDb, ISBN or Amazon id.")
                            .foregroundStyle(.secondary)
                            .padding(.top, 40)
                            .frame(maxWidth: .infinity)
                    }
                    ForEach(store.entries) { entry in
                        EntryView(entry: entry).id(entry.id)
                    }
                    if store.busy { ProgressView().frame(maxWidth: .infinity) }
                }
                .padding()
            }
            .onChange(of: store.entries.count) {
                if let last = store.entries.last { withAnimation { proxy.scrollTo(last.id, anchor: .top) } }
            }
        }
    }

    private var input: some View {
        HStack {
            TextField("Search", text: $draft)
                .textFieldStyle(.roundedBorder)
                #if os(iOS)
                .autocorrectionDisabled() // titles and names aren't dictionary words
                #endif
                .focused($inputFocused)
                .submitLabel(.search)
                .onSubmit(send)
            Button(action: send) { Image(systemName: "arrow.up.circle.fill").font(.title2) }
                .disabled(draft.trimmingCharacters(in: .whitespaces).isEmpty || store.busy)
                .buttonStyle(.borderless)
        }
        .padding()
    }

    private func send() {
        let text = draft
        draft = ""
        Task { await store.send(text) }
    }
}

private struct EntryView: View {
    let entry: ChatEntry

    var body: some View {
        switch entry.role {
        case .user:
            Text(entry.text ?? "")
                .padding(.horizontal, 12).padding(.vertical, 8)
                .background(.tint.opacity(0.15), in: RoundedRectangle(cornerRadius: 12))
                .frame(maxWidth: .infinity, alignment: .trailing)
        case .problem:
            Label(entry.text ?? "", systemImage: "exclamationmark.triangle")
                .foregroundStyle(.orange)
        case .assistant:
            VStack(alignment: .leading, spacing: 12) {
                ForEach(Array(entry.parts.enumerated()), id: \.offset) { _, part in
                    PartView(part: part)
                }
            }
        }
    }
}
