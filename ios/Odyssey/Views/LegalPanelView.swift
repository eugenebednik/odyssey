import OdysseyKit
import SwiftUI

/// How it works, Privacy, Cookies and Terms: four pages, each with the way back, its own table of
/// contents and nothing else. All of it is text from the API and shown as text; the address of the
/// contact form is the only thing in it that becomes a link.
struct LegalPanelView: View {
    let content: LegalContent
    let page: InfoPage
    let back: () -> Void

    @AccessibilityFocusState private var focus: String?

    private struct Item: Identifiable {
        let name: String
        var kind: String?
        let text: [String]
        var id: String { name }
    }

    private struct Part: Identifiable {
        var heading: String?
        var text: [String] = []
        var items: [Item] = []
        var id: String { heading ?? "" }
    }

    private var parts: [Part] {
        // The policy points to it by this name, so it is on that page too.
        let services = Part(heading: "Data and services", items: content.attributions.map { Item(name: $0.name, text: [$0.detail]) })
        switch page {
        case .about: return [Part(text: content.about)]
        case .privacy:
            return [Part(heading: "In short", text: content.privacy.summary)] + content.privacy.detail.map { Part(heading: $0.heading, text: [$0.body]) } + [services]
        case .cookies:
            return [
                Part(heading: "In short", text: content.cookies.summary),
                Part(heading: "What is kept, and for how long", items: content.cookies.detail.map { Item(name: $0.name, kind: $0.kind, text: [$0.purpose, $0.retention]) }),
            ]
        case .terms: return content.disclaimer.map { Part(heading: $0.heading, text: [$0.body]) } + [services]
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button(action: back) { Label("Back to Odyssey", systemImage: "chevron.left").labelStyle(TightLabelStyle()) }
                .buttonStyle(LinkButtonStyle())
                .padding(.horizontal, 20)
                .padding(.vertical, 4)
                .frame(maxWidth: 680, alignment: .leading)
                .frame(maxWidth: .infinity)
            Divider1()
            ScrollViewReader { reader in
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        Text(page.title).odyHeading(28).accessibilityAddTraits(.isHeader).accessibilityFocused($focus, equals: "title")
                        if parts.count > 1 { contents(reader) }
                        ForEach(parts) { part in section(part) }
                        Text(content.copyright).odyQuiet().padding(.top, 28)
                    }
                    .padding(EdgeInsets(top: 20, leading: 20, bottom: 32, trailing: 20))
                    .frame(maxWidth: 680, alignment: .leading)
                    .frame(maxWidth: .infinity)
                }
            }
        }
        .background { Theme.canvasDeep.ignoresSafeArea() }
        .onAppear { focus = "title" }
        .accessibilityAddTraits(.isModal)
    }

    private func contents(_ reader: ScrollViewProxy) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(parts) { part in
                if let heading = part.heading {
                    Button(heading) {
                        withAnimation(.easeOut(duration: 0.2)) { reader.scrollTo(heading, anchor: .top) }
                        focus = heading
                    }
                    .buttonStyle(LinkButtonStyle())
                }
            }
        }
        .padding(.top, 8)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("On this page")
    }

    private func section(_ part: Part) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if let heading = part.heading {
                Text(heading).odyHeading(19).accessibilityAddTraits(.isHeader).accessibilityFocused($focus, equals: heading).padding(.top, 26).id(heading)
            }
            ForEach(Array(part.text.enumerated()), id: \.offset) { _, text in paragraph(text) }
            ForEach(part.items) { item in
                VStack(alignment: .leading, spacing: 3) {
                    Text(item.name).odyFont(15.5, .medium).foregroundStyle(Theme.text)
                    if let kind = item.kind { Text(kind).odyQuiet() }
                    ForEach(Array(item.text.enumerated()), id: \.offset) { _, text in paragraph(text) }
                }
                .padding(.top, 6)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func paragraph(_ text: String) -> some View {
        Text(Self.linked(text, to: content.contactUrl)).odyFont(15).lineSpacing(4).foregroundStyle(Theme.textSecondary).fixedSize(horizontal: false, vertical: true)
    }

    private static func linked(_ text: String, to address: String) -> AttributedString {
        var all = AttributedString(text)
        guard !address.isEmpty, let url = URL(string: address), let place = all.range(of: address) else { return all }
        var link = AttributedString(address.replacingOccurrences(of: "https://", with: ""))
        link.link = url
        all.replaceSubrange(place, with: link)
        return all
    }
}
