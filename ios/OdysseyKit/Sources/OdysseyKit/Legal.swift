import Foundation
import Observation

// The About / Legal text lives server-side so the web and iPhone apps cannot drift apart, and is
// cached aggressively: it changes at most once in a while, and the panel has to work offline.

public struct LegalSection: Codable, Sendable, Equatable, Identifiable {
    public var heading: String
    public var body: String

    public init(heading: String, body: String) {
        self.heading = heading
        self.body = body
    }

    public var id: String { heading }
}

public struct LegalAttribution: Codable, Sendable, Equatable, Identifiable {
    public var name: String
    public var detail: String

    public init(name: String, detail: String) {
        self.name = name
        self.detail = detail
    }

    public var id: String { name }
}

/// One entry in the cookies-and-storage table: what is kept, where, why and for how long.
public struct LegalStorageItem: Codable, Sendable, Equatable, Identifiable {
    public var name: String
    public var kind: String
    public var purpose: String
    public var retention: String

    public init(name: String, kind: String, purpose: String, retention: String) {
        self.name = name
        self.kind = kind
        self.purpose = purpose
        self.retention = retention
    }

    public var id: String { name }
}

/// A prose summary plus, for cookies, the table of what is stored.
public struct LegalPolicy<Detail: Codable & Sendable & Equatable>: Codable, Sendable, Equatable {
    public var summary: [String]
    public var detail: [Detail]

    public init(summary: [String] = [], detail: [Detail] = []) {
        self.summary = summary
        self.detail = detail
    }

    public var isEmpty: Bool { summary.isEmpty && detail.isEmpty }
}

public struct LegalContent: Codable, Sendable, Equatable {
    /// The date the texts last changed, "2026-12-23". Empty in a copy from before they said so.
    public var updated: String
    public var app: String
    public var tagline: String
    public var authors: [String]
    public var year: Int
    /// Computed per request server-side, so the notice stays current on its own.
    public var copyright: String
    /// Where a privacy or GDPR rights request goes.
    public var contactUrl: String
    public var about: [String]
    public var privacy: LegalPolicy<LegalSection>
    public var cookies: LegalPolicy<LegalStorageItem>
    public var disclaimer: [LegalSection]
    public var attributions: [LegalAttribution]

    public init(
        updated: String = "", app: String, tagline: String, authors: [String] = [], year: Int, copyright: String,
        contactUrl: String = "", about: [String] = [], privacy: LegalPolicy<LegalSection> = .init(),
        cookies: LegalPolicy<LegalStorageItem> = .init(), disclaimer: [LegalSection] = [],
        attributions: [LegalAttribution] = []
    ) {
        self.updated = updated
        self.app = app
        self.tagline = tagline
        self.authors = authors
        self.year = year
        self.copyright = copyright
        self.contactUrl = contactUrl
        self.about = about
        self.privacy = privacy
        self.cookies = cookies
        self.disclaimer = disclaimer
        self.attributions = attributions
    }

    /// The contact form. One that the API did not name is where it was when this version was made.
    public var contactForm: URL? { URL(string: contactUrl.isEmpty ? Self.bundled.contactUrl : contactUrl) }

    /// Spelled out rather than synthesised: the nested policies are decoded by hand below,
    /// which needs these keys to be nameable.
    enum CodingKeys: String, CodingKey {
        case updated, app, tagline, authors, year, copyright, contactUrl, about, privacy, cookies, disclaimer, attributions
    }

    /// Lists may be absent on an older payload — empty, not a decoding failure.
    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        updated = try container.decodeIfPresent(String.self, forKey: .updated) ?? ""
        app = try container.decodeIfPresent(String.self, forKey: .app) ?? "Odyssey"
        tagline = try container.decodeIfPresent(String.self, forKey: .tagline) ?? ""
        authors = try container.decodeIfPresent([String].self, forKey: .authors) ?? []
        year = try container.decodeIfPresent(Int.self, forKey: .year) ?? Calendar(identifier: .gregorian).component(.year, from: Date())
        copyright = try container.decodeIfPresent(String.self, forKey: .copyright) ?? ""
        contactUrl = try container.decodeIfPresent(String.self, forKey: .contactUrl) ?? ""
        about = try container.decodeIfPresent([String].self, forKey: .about) ?? []
        privacy = Self.policy(container, CodingKeys.privacy, itemsKey: "sections")
        cookies = Self.policy(container, CodingKeys.cookies, itemsKey: "items")
        disclaimer = try container.decodeIfPresent([LegalSection].self, forKey: .disclaimer) ?? []
        attributions = try container.decodeIfPresent([LegalAttribution].self, forKey: .attributions) ?? []
    }

    /// Mirrors `init(from:)`, and has to: encoding used to be synthesised, which wrote
    /// `LegalPolicy`'s own property name — `detail` — where the decoder looks for "sections"
    /// and "items". Nothing noticed until a copy made the round trip, and
    /// `UserDefaultsLegalStore` re-encodes the fetched content to keep it between launches. So
    /// from the second launch on, the privacy sections and the cookies table came back empty
    /// and the panel rendered prose alone, looking finished.
    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(updated, forKey: .updated)
        try container.encode(app, forKey: .app)
        try container.encode(tagline, forKey: .tagline)
        try container.encode(authors, forKey: .authors)
        try container.encode(year, forKey: .year)
        try container.encode(copyright, forKey: .copyright)
        try container.encode(contactUrl, forKey: .contactUrl)
        try container.encode(about, forKey: .about)
        try Self.encodePolicy(privacy, into: &container, forKey: .privacy, itemsKey: "sections")
        try Self.encodePolicy(cookies, into: &container, forKey: .cookies, itemsKey: "items")
        try container.encode(disclaimer, forKey: .disclaimer)
        try container.encode(attributions, forKey: .attributions)
    }

    private static func encodePolicy<Detail: Codable & Sendable & Equatable>(
        _ policy: LegalPolicy<Detail>, into container: inout KeyedEncodingContainer<CodingKeys>,
        forKey key: CodingKeys, itemsKey: String
    ) throws {
        guard let summaryKey = PolicyKey(stringValue: "summary"),
              let detailKey = PolicyKey(stringValue: itemsKey)
        else { return }
        var nested = container.nestedContainer(keyedBy: PolicyKey.self, forKey: key)
        try nested.encode(policy.summary, forKey: summaryKey)
        try nested.encode(policy.detail, forKey: detailKey)
    }

    /// The API nests each policy under its own item key ("sections", "items"); an older
    /// payload may send a bare array of strings, which still decodes as a summary.
    private static func policy<Detail: Codable & Sendable & Equatable>(
        _ container: KeyedDecodingContainer<CodingKeys>, _ key: CodingKeys, itemsKey: String
    ) -> LegalPolicy<Detail> {
        // An older payload sent a bare array of strings; that still reads as a summary.
        if let strings = try? container.decode([String].self, forKey: key) {
            return LegalPolicy(summary: strings)
        }
        guard let nested = try? container.nestedContainer(keyedBy: PolicyKey.self, forKey: key),
              let summaryKey = PolicyKey(stringValue: "summary"),
              let detailKey = PolicyKey(stringValue: itemsKey)
        else {
            return LegalPolicy()
        }
        let summary = (try? nested.decode([String].self, forKey: summaryKey)) ?? []
        var detail = (try? nested.decode([Detail].self, forKey: detailKey)) ?? []
        // A copy stored by the build that encoded this as "detail" still reads, so an installed
        // app heals on the next launch instead of waiting for a fetch to replace the cache.
        if detail.isEmpty, let storedKey = PolicyKey(stringValue: "detail") {
            detail = (try? nested.decode([Detail].self, forKey: storedKey)) ?? []
        }
        return LegalPolicy(summary: summary, detail: detail)
    }

    private struct PolicyKey: CodingKey {
        var stringValue: String
        var intValue: Int? { nil }
        init?(stringValue: String) { self.stringValue = stringValue }
        init?(intValue: Int) { nil }
    }

    /// The last known response, compiled in so the panel works before the first fetch and with
    /// no network at all. The server's copy wins whenever one has been fetched.
    public static let bundled: LegalContent = {
        (try? JSONDecoder().decode(LegalContent.self, from: Data(bundledJSON.utf8)))
            ?? LegalContent(app: "Odyssey", tagline: "What is open around you, right now.", year: 2026, copyright: "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.")
    }()

    static let bundledJSON = #"""
    {
      "app": "Odyssey",
      "tagline": "What is open around you, right now.",
      "authors": [
        "Roman Javadyan",
        "Eugene Bednik"
      ],
      "updated": "2026-12-25",
      "year": 2026,
      "copyright": "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.",
      "contactUrl": "https://eugenebednik.com/#contact",
      "about": [
        "Odyssey plans a day out in three steps. Say it: tell it in your own words what you feel like doing, such as museums, a bike ride or somewhere to eat. Pick places: it shows what is open nearby at the time you choose, and you add the ones you like. Your day: it puts them in order, one loop out from where you start and back again, so that the way stays short and each place is still open when you get there.",
        "You can change the day by hand, open directions to the next stop, save the day as a PDF, or send it to friends as a link. The link works for 30 days, needs no account, and never shows where you start.",
        "All of that works without signing in, and while you plan our servers keep nothing of it. The places you picked, the finished day and where it starts, which can be where you are, stay in your own browser, or on your own phone if you use the app, so that a reload or closing the app does not lose them. They are kept until the day after, and you can clear them at any time.",
        "Sign in and you can also start a group trip: send a link, and whoever joins can choose to put themselves on the map so the group can see where everyone is. Friends join with a name and need no account. A trip has a last day. The moment it is over, nobody is shown on the map any more, and 30 days later the trip deletes itself.",
        "Built by Roman Javadyan and Eugene Bednik."
      ],
      "privacy": {
        "summary": [
          "Planning a day works without an account, and our servers keep nothing at all of it. Three things do put something of yours on our servers, and only if you choose them. Signing in keeps an account, so that you can start a group trip. Joining a group trip keeps the name you type and, only while you switch it on, your current position, where the others in that trip can see it. And sending a day as a link keeps its stops and times for 30 days.",
          "The places you picked, the day you made and where it starts, which can be where you are, stay in your own browser, or on your own phone if you use the app, so that a reload or closing the app does not lose them. We do not see them there. They are removed when you open Odyssey again after the day is over, and you can clear them whenever you like.",
          "Even then we hold only where you are now — never where you have been. Each update replaces the last, so there is no trail of your movements anywhere in Odyssey, and no way for us to produce one."
        ],
        "sections": [
          {
            "heading": "Using Odyssey without an account",
            "body": "Searching, planning a day and exporting a PDF need no account, and we keep no record of them. Your location, or the place you typed, and the words of your request are used to answer that one question and then let go. Answers are held for about fifteen minutes, so that asking the same thing again is quick. They are filed under a code made from a rounded location and the request text (a one-way hash), which cannot be turned back into either. The travel times and the route of a day are held for the same fifteen minutes in the same way, so that changing the day is quick. What a place is called, whether you typed it or are standing in it, is held like that for a day. None of it says whose it is, and it expires by itself. We cannot tell one anonymous visitor from another, and we do not try to."
          },
          {
            "heading": "The day kept on your own device",
            "body": "So that a reload, or closing the app, does not lose your day, Odyssey keeps it on the device you made it on: in your browser's own storage, or in the app's private storage on your phone or tablet. What is kept is the places you picked, the finished day with its times, where it starts, which can be where you are, and the place, time and distance you chose. The words of your searches, the lists of results and the positions of people in a group trip are not kept. Keeping it sends nothing to us or to anyone else, and the apps leave it out of the phone's backups. It is kept until the end of the day after the one it is for, and never longer than 30 days after you last changed it; the next time you open Odyssey after that, it is removed. To remove it sooner, choose Clear my day, under your day or in the Menu. Signing out and deleting your account remove it too. On a computer you share with others, clear it before you leave: whoever opens Odyssey in the same browser sees it."
          },
          {
            "heading": "If you sign in",
            "body": "Signing in is through Apple or Google (in the Android app through Google), and it is needed only to start a group trip. Odyssey has no password for you to choose and no password of yours to lose: we never see one. From the provider we keep the identifier they use for you, your name, and your email address where they give us one — Apple in particular may send a relay address or none at all, and that is fine. We do not receive your Apple or Google password, contacts, photos, or anything else in those accounts. Signing in with Apple and signing in with Google make two separate accounts, even for the same person: we do not try to guess that they belong together. Odyssey could once keep a day plan with an account. It no longer does; one kept that way before is deleted with the account. You can delete your account yourself at any time: open the Menu, choose Your account, then Delete my account."
          },
          {
            "heading": "Group trips and sharing where you are",
            "body": "A group trip is a link. Anyone holding it can open the trip, put in a name, and see the trip's map — so share it only with the people you mean to. The others in the trip see the name you put in. Joining does not share your position: that is a separate switch, off until you turn it on, and turning it off erases the position we hold rather than merely hiding it. While it is on, your device sends its position every few seconds so the others in that trip see you move; it does this only while Odyssey is open on your screen, never in the background. We keep exactly one position per person and overwrite it each time, so nobody — not the host, not us, not anyone who ever got hold of our database — can reconstruct your route. A position we have not heard updated for a few minutes, because you closed Odyssey for example, stops being shown at all. Sharing also stops by itself the moment the trip is over, for everyone at once: from then on nobody is shown. A position that is no longer shown is erased within a few minutes, or a few hours later at most if one of our servers has a problem. A trip is over when its last day ends by the clock at the place, or, when the group is still out after midnight, at the end of the last stop. Whoever starts the trip sets the last day and can change it, and a day that someone adds for a later date moves it there. If a trip goes on after it was over, that puts nobody back on the map: each person has to turn sharing on again. Besides the last day and its time zone, a trip can hold one day plan for everyone in it: its stops and times, and the name of who added it, but not where that person started from."
          },
          {
            "heading": "Reports, blocks and removals in a group trip",
            "body": "If somebody in a group trip should not be there, or something is wrong with the day on it, you can report that to the person who started the trip. They read what it is about and the reason you chose from a short list, but not who sent it. We keep who reported whom only so that one person counts once, and we keep no words of yours and no time. Blocking somebody hides the two of you from each other on the map, and they are not told. When the person who started the trip removes somebody, the name and position of that person are deleted at once; if they were signed in, we note that this account cannot join that trip again. A report goes once it has been dealt with. Reports and blocks also go when one of the two people leaves, and all of it is deleted with the trip at the latest."
          },
          {
            "heading": "Plans you share as a link",
            "body": "Sharing a plan makes a link that anyone holding it can open, with or without an account, so send it only to the people you mean to. Choosing Send a link is what asks us to keep it, and nothing is kept before that. We keep a title with the date, the travel mode, and each stop's name, kind, location and times. We do not keep where you started from or the route from there, and nothing in it says who shared it. The link stops working, and the plan is deleted, 30 days after you share it."
          },
          {
            "heading": "What we never collect",
            "body": "No advertising or analytics identifiers, no cross-site tracking, no device fingerprinting, no history of your searches, and no history of your movements. (The map inside the phone apps is made by Google and collects some things for Google; \"What Google gets\" says which.) Nothing is sold, rented or shared with anyone for marketing. We do not build a profile of you, and the shape of what we store makes it impossible to build one after the fact."
          },
          {
            "heading": "Why we may use it",
            "body": "The law asks us to name a reason, the lawful basis, for each thing we use. Answering a search uses your location because that is the service you asked for at that moment. An account exists to provide the features you signed in for. Sharing your position in a group trip rests on your consent: you give it by turning sharing on, and you withdraw it by turning sharing off, leaving the trip, or closing the app — each as easy as the other, and none of them harder than giving it in the first place. It ends by itself when the trip is over. Reports, blocks and removals rest on the interest that the people in a trip have in being safe from each other. The day kept on your own device is there because you made it and would otherwise lose it. Your browser or phone asking whether to share location is a separate consent you give to your device, and you can withdraw it there at any time. Odyssey still works without location access: you can type a place instead."
          },
          {
            "heading": "Who else sees it",
            "body": "Your position in a group trip is visible to the other members of that trip, which is the point of it, except to those you have blocked or who have blocked you, and to no other person. Answering a search means sending the search area and your request to the services under \"Data and services\" below: Google Maps Platform for places, addresses, opening hours, travel times and the map itself, and a large language model for interpreting the request and writing the descriptions. The model is run by Anthropic, which may not use your request to train its models and deletes it within 30 days, unless the law or its rules against misuse make it keep it longer. Our servers and database are run for us by a hosting provider, and Cloudflare carries the website to your browser and protects it from attacks. Anthropic, the hosting provider and Cloudflare do this work for us, under their own terms (the law calls them processors). None of the services on this page are sent your account details in order to answer a search."
          },
          {
            "heading": "What Google gets",
            "body": "Places, addresses, opening hours, travel times and the map are Google's. From our servers Google gets the words and the area of a search, and the places a day goes to with where it starts. In a group trip it also gets your position when Odyssey works out your way to the next stop. No name goes with any of that. The map itself comes to your device straight from Google, which therefore sees your internet address and the part of the map you look at. In the phone apps the map is a component made by Google, which also tells Google when it crashes, how the map is used, what kind of phone it runs on, and an identifier that stands for the component and does not name you. Google decides for itself what it does with all this, may also use it to provide and improve its own products, and is responsible for that itself (the law calls it a controller), under its own privacy policy at policies.google.com/privacy. Directions goes one step further: it opens Google Maps, in your browser or in its app, with the place to go to and, where needed, the place to start from, and the way back can lead to where your day began. From then on it is between you and Google, and the page is in your browser's history like any other you open."
          },
          {
            "heading": "How long anything is kept",
            "body": "Your position in a group trip is erased at once when you turn sharing off. When you close Odyssey, it stops being shown after a few minutes. When the trip is over, nobody is shown from that moment on. In both cases it is erased within a few minutes, or a few hours later at most if one of our servers has a problem. The trip and everything else in it — the members, their names, the day plan — are deleted 30 days after its last day, automatically and whether or not anyone remembers; if the last day changes, so does that date. A trip without a last day, such as one started in an older version of the app, is over and deleted 30 days after it was started. The host can end a trip sooner, which deletes it immediately, and leaving a trip, or deleting your account, removes your name and your last position from it at once. Your account stays until you delete it. A plan shared as a link is deleted 30 days after it is shared. Search answers, travel times and routes expire in about fifteen minutes, and the names of places in a day. The day kept on your own device goes at the end of the day after the one it is for, as described above. Once a day a safety copy of the whole database is made, and it is deleted after 30 days. What you delete is gone from Odyssey at once, but stays in the copies made before that until they are 30 days old, and so does the one position that was there when a copy was made. We use these copies only to repair the database after a failure. Review text from venues is never cached or stored. Server logs record that a request happened, not what it contained: Odyssey never puts coordinates into its own addresses or its logs."
          },
          {
            "heading": "Your rights",
            "body": "Under the GDPR and similar laws you may ask for access to, correction of, or erasure of your personal data, and may object to its processing or ask for it to be restricted or ported. You can do the important ones yourself, immediately and without asking us: turn sharing off, leave a trip, clear your day, or delete your account in the Menu, under Your account — which erases the account, every trip you started with everyone's position inside it, and your name and position in the trips you joined with that account or on that device, and cannot be undone. For anything else, write to us through the contact form at https://eugenebednik.com/#contact. You may also complain to your local data protection authority."
          },
          {
            "heading": "Children",
            "body": "Odyssey is not directed at children. If you are sharing a trip with someone under 16, remember that everyone holding the link can see where the sharers are; the link is the only key, so treat it like one."
          },
          {
            "heading": "Changes and contact",
            "body": "This version is from December 25, 2026. If the policy changes, Odyssey shows you the new version as soon as it could load it; without a connection you see the newest one your device has. The current one is always on the website. For any privacy question, or to exercise any of the rights above, write to us through the contact form at https://eugenebednik.com/#contact. We will answer within one month, as the GDPR requires."
          }
        ]
      },
      "cookies": {
        "summary": [
          "Odyssey sets no cookies of its own. There is no analytics, no advertising and no tracking of any kind, and nothing is shared with anyone for those purposes.",
          "Cloudflare carries the website to your browser and protects it from attacks. It may set a security cookie to remember that your browser passed its check. That cookie is theirs, and we do not use it.",
          "A few things are kept on your device so that Odyssey is the way you left it, your day included — in local storage in your browser, or in the app's own private storage on a phone. Only Odyssey can read them. The passes are sent to our own API as proof of who you are; nothing else is sent anywhere by being kept. The day is left out of your phone's backups; the other things can be part of a backup you make of your phone. Clearing your browser data removes them and signs you out. On a phone, sign out in the Menu first, then delete the app.",
          "The ones that remember the choices and the day you made yourself are what the ePrivacy rules call strictly necessary, and no consent is required for them. The sign-in and trip passes are necessary to provide features you explicitly asked for. We tell you about all of them anyway.",
          "The map is loaded from Google Maps, and Google may set its own cookies or storage when it does. That is outside our control and is governed by Google's own privacy policy."
        ],
        "items": [
          {
            "name": "odyssey.prefs",
            "kind": "On your device · first-party",
            "purpose": "Your choices: kilometres or miles, °C or °F, the 12- or 24-hour clock, how far to look, and walking or driving. Nothing about you or where you have been.",
            "retention": "Until you clear your browser or app data."
          },
          {
            "name": "odyssey.day",
            "kind": "On your device · first-party",
            "purpose": "The places you picked and the day you made, so that a reload or closing the app does not lose them: the stops and their times, where the day starts, which can be where you are, and the place, time and distance you chose. Not the words of your searches, and nobody's position in a group trip.",
            "retention": "Until the end of the day after the one it is for, and never longer than 30 days after your last change. It is removed when you next open Odyssey after that. Sooner if you choose Clear my day, sign out or delete your account."
          },
          {
            "name": "odyssey.legal",
            "kind": "On your device · first-party",
            "purpose": "A copy of this notice and its version, so that How it works, Privacy, Cookies and Terms open at once and work offline.",
            "retention": "Until you clear your browser or app data."
          },
          {
            "name": "Session token",
            "kind": "On your device · first-party",
            "purpose": "A short-lived anonymous token that lets the app call our API. While you are signed out it identifies a session rather than a person, and it is held only in memory.",
            "retention": "Discarded when you close the tab or quit the app."
          },
          {
            "name": "Sign-in token",
            "kind": "On your device · first-party",
            "purpose": "Only once you sign in. It stands in for your account so you are not asked to sign in again every hour. Deleting it, or signing out, ends the session.",
            "retention": "30 days, or until you sign out or clear your data."
          },
          {
            "name": "Trip pass",
            "kind": "On your device · first-party",
            "purpose": "One per group trip you have joined or started, kept with the code of its link, the trip's name and when it is over. It tells the trip that you are the person who already joined, so that opening Odyssey again does not add you a second time, and it lets Odyssey show you the way back to the trip. It carries no position and grants nothing beyond that one trip.",
            "retention": "Until the trip is deleted, 30 days after its last day: Odyssey removes it the next time you open it after that. Sooner if you leave the trip, sign out, delete your account or clear your data."
          },
          {
            "name": "The trip you left",
            "kind": "On your device · first-party",
            "purpose": "The link code and the name of the last group trip you left and when it is over, so that you can join it again with one tap.",
            "retention": "Until the trip is over: Odyssey removes it the next time you open it after that. Sooner if you join again, sign out or clear your browser or app data."
          },
          {
            "name": "vue-router:scroll",
            "kind": "In the browser tab · first-party, on the website only",
            "purpose": "How far down you were on the pages of this tab, by their address, so that Back returns you to the same spot.",
            "retention": "Until you close the tab."
          },
          {
            "name": "cf_clearance",
            "kind": "Cookie · set by Cloudflare, on the website only",
            "purpose": "Remembers that your browser passed Cloudflare's security check, so that you are not checked on every page.",
            "retention": "Up to one year; Cloudflare decides. Clearing your browser's cookies removes it."
          }
        ]
      },
      "disclaimer": [
        {
          "heading": "No warranty",
          "body": "Odyssey is provided as is and as available, without warranty of any kind, whether express or implied, including any implied warranty of merchantability, fitness for a particular purpose or non-infringement. We do not promise that it will be accurate, available or uninterrupted."
        },
        {
          "heading": "Information can be wrong",
          "body": "Opening hours, addresses, ratings, travel times and suggestions come from third-party sources and from automated language models. They may be incomplete, out of date or simply incorrect. Confirm opening hours, prices, access and suitability with the venue itself before you set out, and treat every time and distance shown here as an estimate rather than a promise."
        },
        {
          "heading": "Your decisions are your own",
          "body": "You are responsible for your own safety and for what you choose to do, where you travel and how you get there. Obey local laws, road rules and posted guidance, take sensible precautions, and do not use the app while driving or otherwise operating a vehicle."
        },
        {
          "heading": "In a group trip, be kind",
          "body": "A group trip is for people who know each other. Use a name the others know, and do not pretend to be somebody else. No insults, threats, harassment, hate, sexual content or anything illegal in your name, in the name of a trip or in a day plan, and do not use a trip to follow somebody who does not want that. The person who started a trip can remove anybody from it, and we may delete a trip or an account that breaks these rules. If somebody breaks them, report or block them in the trip. If the trouble is the person who started it, or it is serious, write to us through the contact form at https://eugenebednik.com/#contact. If somebody is in danger, call the emergency services first."
        },
        {
          "heading": "Limitation of liability",
          "body": "To the maximum extent permitted by law, the authors of Odyssey accept no liability for any loss, damage, injury, cost, delay or inconvenience arising out of or connected with your use of the app or your reliance on anything it shows you, whether direct, indirect, incidental, special or consequential, and whether or not such loss was foreseeable."
        },
        {
          "heading": "No affiliation or endorsement",
          "body": "Odyssey is not affiliated with, endorsed by, sponsored by or acting on behalf of any venue, business or organisation it lists. Appearing in a result or a plan is not a recommendation, and names and trade marks belong to their respective owners."
        },
        {
          "heading": "Google Maps",
          "body": "Odyssey includes features and content of Google Maps. By using them you accept the current versions of the Google Maps/Google Earth Additional Terms of Service, at maps.google.com/help/terms_maps.html, and of the Google Privacy Policy, at policies.google.com/privacy."
        },
        {
          "heading": "Where local law says otherwise",
          "body": "Some jurisdictions do not allow the exclusion of certain warranties or the limitation of certain liabilities, so parts of the above may not apply to you. Nothing here excludes or limits any liability that cannot lawfully be excluded or limited, including liability for death or personal injury caused by negligence, or for fraud."
        }
      ],
      "attributions": [
        {
          "name": "Google Maps Platform",
          "detail": "Maps, places, addresses, opening hours, ratings, travel times and weather. Subject to Google’s own terms and privacy policy."
        },
        {
          "name": "Large language models",
          "detail": "Descriptions, summaries and day plans are generated automatically. Suggestions of what to try are checked against the venue’s own reviews before they are shown, and labelled with where they came from."
        }
      ]
    }
    """#
}

/// What a conditional GET came back with.
public enum LegalFetch: Sendable, Equatable {
    case modified(LegalContent, etag: String?)
    /// `304`: the stored copy is still current.
    case notModified
}

/// Where the fetched copy is kept between launches. Not user data — the same public text
/// everyone receives.
public protocol LegalStoring: Sendable {
    func load() -> (content: LegalContent, etag: String?)?
    func save(_ content: LegalContent, etag: String?)
    /// A 304 refreshes nothing but the knowledge that the copy is current.
    func touch(etag: String?)
}

public final class UserDefaultsLegalStore: LegalStoring, @unchecked Sendable {
    private let defaults: UserDefaults
    private let contentKey = "odyssey.legal.payload"
    private let etagKey = "odyssey.legal.etag"

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func load() -> (content: LegalContent, etag: String?)? {
        guard let data = defaults.data(forKey: contentKey),
              let content = try? JSONDecoder().decode(LegalContent.self, from: data)
        else { return nil }
        return (content, defaults.string(forKey: etagKey))
    }

    public func save(_ content: LegalContent, etag: String?) {
        guard let data = try? JSONEncoder().encode(content) else { return }
        defaults.set(data, forKey: contentKey)
        if let etag {
            defaults.set(etag, forKey: etagKey)
        } else {
            defaults.removeObject(forKey: etagKey)
        }
    }

    public func touch(etag: String?) {
        guard defaults.data(forKey: contentKey) != nil, let etag else { return }
        defaults.set(etag, forKey: etagKey)
    }
}

/// Feeds the About / Legal panel. Renders instantly from the stored (or bundled) copy and
/// revalidates once per launch in the background — never blocking anything.
@MainActor
@Observable
public final class LegalModel {
    public private(set) var content: LegalContent
    /// True once this launch has fetched or revalidated; the panel does not wait for it.
    public private(set) var hasRefreshed = false

    @ObservationIgnored private let api: OdysseyAPI
    @ObservationIgnored private let store: LegalStoring
    @ObservationIgnored private var etag: String?
    @ObservationIgnored private var refreshing = false

    public init(api: OdysseyAPI, store: LegalStoring = UserDefaultsLegalStore()) {
        self.api = api
        self.store = store
        content = .bundled
        // The texts in the app are promises about this version of it. A copy from before they
        // changed, which an older version left here, is not used.
        if let stored = store.load(), stored.content.updated >= content.updated {
            content = stored.content
            etag = stored.etag
        }
    }

    /// At most one network call per launch. Failures are silent: whatever is on screen stays.
    public func refreshOnce() async {
        guard !hasRefreshed, !refreshing else { return }
        refreshing = true
        defer { refreshing = false }

        do {
            switch try await api.legal(ifNoneMatch: etag) {
            case .modified(let fresh, let newETag):
                // The server is still on the texts from before this version.
                guard fresh.updated >= LegalContent.bundled.updated else { break }
                content = fresh
                etag = newETag
                store.save(fresh, etag: newETag)
            case .notModified:
                store.touch(etag: etag)
            }
            hasRefreshed = true
        } catch {
            // Offline, rate-limited, anything: the stored or bundled copy is already showing.
        }
    }

    /// The footer's copyright line.
    public var copyright: String { content.copyright }
}
