import SwiftUI
import BrdzaiKit

struct PartView: View {
    let part: MessagePart

    var body: some View {
        switch part {
        case .text(let t): Text(t.text).textSelection(.enabled)
        case .card(let c): CardView(card: c)
        case .choices(let ch): ChoicesView(choices: ch)
        case .media(let m): MediaView(media: m)
        case .unknown: EmptyView()
        }
    }
}

/** A picture loaded straight from its CDN (no token), or a placeholder. */
struct Poster: View {
    let url: String?
    let width: CGFloat
    let height: CGFloat

    var body: some View {
        AsyncImage(url: url.flatMap(URL.init(string:))) { phase in
            if let image = phase.image {
                image.resizable().scaledToFit()
            } else {
                RoundedRectangle(cornerRadius: 4).fill(.quaternary)
                    .overlay(Image(systemName: "film").foregroundStyle(.secondary))
            }
        }
        .frame(width: width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: 4))
    }
}

struct CardView: View {
    static let imageHeight: CGFloat = 150
    let card: CardPart

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 12) {
                if card.thumbUrl != nil { Poster(url: card.thumbUrl, width: 100, height: Self.imageHeight) }
                VStack(alignment: .leading, spacing: 4) {
                    Text(heading).font(.headline)
                    if let s = card.subtitle { Text(s).font(.subheadline).foregroundStyle(.secondary) }
                    ForEach(card.facts.sorted(by: { $0.key < $1.key }), id: \.key) { k, v in
                        Text("\(k): \(v)").font(.caption)
                    }
                    ForEach(card.notes, id: \.self) { Text($0).font(.caption).foregroundStyle(.secondary) }
                }
            }
            if let summary = card.summary { Text(summary).font(.callout) }
            ActionButtons(actions: card.actions)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.background.secondary, in: RoundedRectangle(cornerRadius: 12))
    }

    private var heading: String { card.year.map { "\(card.title) (\($0))" } ?? card.title }
}

struct ChoicesView: View {
    @Environment(ChatStore.self) private var store
    let choices: ChoicesPart

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(choices.prompt).font(.subheadline).foregroundStyle(.secondary)
            ForEach(choices.options) { option in
                Button {
                    if let a = option.actions.first(where: \.isDefault) ?? option.actions.first {
                        Task { await store.run(a) }
                    }
                } label: {
                    HStack(spacing: 10) {
                        Poster(url: option.thumbUrl, width: 40, height: 60)
                        VStack(alignment: .leading) {
                            Text(option.year.map { "\(option.title) (\($0))" } ?? option.title)
                            if let n = option.notes.first { Text(n).font(.caption).foregroundStyle(.secondary) }
                        }
                        Spacer()
                        Image(systemName: "chevron.right").foregroundStyle(.tertiary)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(store.busy)
            }
        }
    }
}

/** A card's actions: links open here; ones with input let you edit it first; the rest run on the server. */
struct ActionButtons: View {
    @Environment(ChatStore.self) private var store
    @Environment(\.openURL) private var openURL
    let actions: [ActionRef]
    @State private var editing: ActionRef?
    @State private var text = ""

    var body: some View {
        if !actions.isEmpty {
            HStack {
                ForEach(actions) { a in
                    if a.isDefault {
                        Button(a.label) { perform(a) }.buttonStyle(.borderedProminent)
                    } else {
                        Button(a.label) { perform(a) }.buttonStyle(.bordered)
                    }
                }
            }
            .controlSize(.small)
            .disabled(store.busy)
            .alert(editing?.label ?? "", isPresented: Binding(get: { editing != nil }, set: { if !$0 { editing = nil } })) {
                TextField("Title (Year)", text: $text)
                Button("Cancel", role: .cancel) { editing = nil }
                Button("Add") {
                    if let a = editing, !text.trimmingCharacters(in: .whitespaces).isEmpty {
                        Task { await store.run(a, input: text) }
                    }
                    editing = nil
                }
            }
        }
    }

    private func perform(_ a: ActionRef) {
        if let u = a.url.flatMap(URL.init(string:)) { openURL(u); return }
        if let input = a.input { text = input; editing = a; return }
        Task { await store.run(a) }
    }
}

struct MediaView: View {
    @Environment(AppSettings.self) private var settings
    let media: MediaPart

    var body: some View {
        let client = settings.client()
        HStack {
            Text(media.title)
            Spacer()
            if let u = client?.absolute(media.streamUrl) { Link("Play", destination: u) }
            if let u = client?.absolute(media.downloadUrl) { Link("Download", destination: u) }
        }
        .padding(12)
        .background(.background.secondary, in: RoundedRectangle(cornerRadius: 12))
    }
}
