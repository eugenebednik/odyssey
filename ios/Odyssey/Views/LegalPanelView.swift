import OdysseyKit
import SwiftUI

/// Which section the panel opens on.
enum LegalPanelSection: String, Identifiable, CaseIterable {
    case about, legal

    var id: String { rawValue }
    var title: String { self == .about ? "About" : "Legal" }
}

/// About / Legal in the existing glass dialog language. The body scrolls; Close stays pinned.
struct LegalPanelView: View {
    let model: LegalModel
    let section: LegalPanelSection

    @Environment(\.dismiss) private var dismiss

    private var content: LegalContent { model.content }

    var body: some View {
        VStack(spacing: 0) {
            header

            ScrollViewReader { scroll in
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        sectionHeading("About").id(LegalPanelSection.about)

                        ForEach(Array(content.about.enumerated()), id: \.offset) { _, paragraph in
                            paragraphText(paragraph)
                        }

                        if !content.privacy.isEmpty {
                            subHeading("Your data")
                            ForEach(Array(content.privacy.enumerated()), id: \.offset) { _, paragraph in
                                paragraphText(paragraph)
                            }
                        }

                        sectionHeading("Legal").id(LegalPanelSection.legal).padding(.top, 22)

                        ForEach(content.disclaimer) { block in
                            subHeading(block.heading)
                            paragraphText(block.body)
                        }

                        if !content.attributions.isEmpty {
                            subHeading("Built with")
                            VStack(alignment: .leading, spacing: 8) {
                                ForEach(content.attributions) { attribution in
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(attribution.name)
                                            .odyFont(13, .medium)
                                            .foregroundStyle(Theme.textSecondary)
                                        Text(attribution.detail)
                                            .odyFont(12.5)
                                            .lineSpacing(3)
                                            .foregroundStyle(Theme.muted)
                                            .fixedSize(horizontal: false, vertical: true)
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .accessibilityElement(children: .combine)
                                }
                            }
                            .padding(.top, 2)
                        }

                        Text(content.copyright)
                            .odyMono(Theme.mutedDim, tracking: 0.6, uppercase: false)
                            .padding(.top, 20)
                            .padding(.bottom, 8)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 22)
                    .padding(.bottom, 8)
                }
                .scrollIndicators(.hidden)
                .onAppear {
                    guard section != .about else { return }
                    scroll.scrollTo(section, anchor: .top)
                }
            }

            Button {
                dismiss()
            } label: {
                Text("Close").frame(maxWidth: .infinity, minHeight: 26)
            }
            .buttonStyle(GlowButtonStyle())
            .frame(minHeight: Theme.hitTarget)
            .padding(.horizontal, 22)
            .padding(.top, 10)
            .padding(.bottom, 12)
        }
        .frame(maxHeight: .infinity, alignment: .top)
        .overlay(alignment: .top) { AccentHairline() }
        .task { await model.refreshOnce() }
    }

    private var header: some View {
        HStack(spacing: 10) {
            LogoMark(size: 24)
            VStack(alignment: .leading, spacing: 1) {
                Text(content.app).odyFont(17, .medium).foregroundStyle(Theme.text)
                Text(content.tagline).odyFont(12).foregroundStyle(Theme.muted).lineLimit(2)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 22)
        .padding(.top, 26)
        .padding(.bottom, 4)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }

    private func sectionHeading(_ text: String) -> some View {
        HStack(spacing: 8) {
            Text(text).odyMono(Theme.accent)
            AccentHairline(opacity: 0.5)
        }
        .padding(.top, 14)
        .padding(.bottom, 8)
        .accessibilityAddTraits(.isHeader)
    }

    private func subHeading(_ text: String) -> some View {
        Text(text)
            .odyFont(14, .medium)
            .foregroundStyle(Theme.text)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.top, 12)
            .padding(.bottom, 3)
            .accessibilityAddTraits(.isHeader)
    }

    private func paragraphText(_ text: String) -> some View {
        Text(text)
            .odyFont(13)
            .lineSpacing(4)
            .foregroundStyle(Theme.textTertiary)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.bottom, 8)
    }
}

/// Quiet footer at the bottom of the idle sheet: About · Legal, then the copyright line.
/// Deliberately the smallest type on screen — it must not compete with the controls above it.
struct LegalFooter: View {
    let copyright: String
    let onOpen: (LegalPanelSection) -> Void

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 4) {
                footerButton(.about)
                Text("·").odyMono(Theme.mutedDeep)
                footerButton(.legal)
                Spacer(minLength: 0)
            }
            .padding(.vertical, -11) // 44pt targets without the visual weight

            if !copyright.isEmpty {
                Text(copyright)
                    .odyMono(Theme.mutedDeep, tracking: 0.5, uppercase: false)
                    .lineLimit(2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.top, 4)
            }
        }
    }

    private func footerButton(_ section: LegalPanelSection) -> some View {
        Button {
            onOpen(section)
        } label: {
            Text(section.title)
                .odyMono(Theme.mutedDim)
                .padding(.horizontal, 2)
                .frame(minHeight: Theme.hitTarget)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint("Opens the \(section.title.lowercased()) panel")
    }
}
