<?php

namespace App\Domain;

use Carbon\CarbonImmutable;

/**
 * The About and Legal text, in one place so the web and iPhone apps cannot drift
 * apart. Both keep a bundled copy for offline use; this is the canonical version.
 *
 * Plain-language boilerplate, not legal advice — have it reviewed before a public
 * launch. The copyright year is computed per request rather than stored, so it
 * stays current without anyone editing it each January.
 */
final class LegalContent
{
    public const AUTHORS = ['Roman Javadyan', 'Eugene Bednik'];

    /**
     * Where privacy requests and GDPR rights requests go: the owner's contact form, so that the
     * policy, the apps and this repository publish no email address.
     */
    public const CONTACT_URL = 'https://eugenebednik.com/#contact';

    /** @return array<string, mixed> */
    public static function toArray(): array
    {
        $year = CarbonImmutable::now()->year;

        return [
            'app' => 'Odyssey',
            'tagline' => 'What is open around you, right now.',
            'authors' => self::AUTHORS,
            'year' => $year,
            'copyright' => sprintf('© %d %s. All rights reserved.', $year, self::authorList()),
            'contactUrl' => self::CONTACT_URL,
            'about' => self::about(),
            'privacy' => self::privacy(),
            'cookies' => self::cookies(),
            'disclaimer' => self::disclaimer(),
            'attributions' => self::attributions(),
        ];
    }

    public static function authorList(): string
    {
        return implode(' and ', self::AUTHORS);
    }

    /** @return list<string> */
    private static function about(): array
    {
        return [
            'Odyssey is a travel companion. Tell it what you feel like doing — museums, a bike ride, somewhere to eat — and it works out where you are, what is actually open at the time you choose, and where those places sit on the map.',
            'Pick a few and it plans the day: a single loop out from where you are and back again, ordered to keep the travelling short and to reach each place while it is still open. You can export the result as a PDF to carry with you.',
            'All of that works without signing in, and without us keeping anything. Sign in and you can also start a group trip: share a link, and whoever joins can choose to put themselves on the map so the group can see where everyone is. Trips last 30 days and then delete themselves.',
            'Built by '.self::authorList().'.',
        ];
    }

    /**
     * The privacy policy. Structured the way the GDPR expects — what is collected, why, on
     * what basis, who receives it, how long it is kept, and what rights you have — but kept
     * short, because the app genuinely holds very little.
     *
     * @return array{summary: list<string>, sections: list<array{heading: string, body: string}>}
     */
    private static function privacy(): array
    {
        return [
            'summary' => [
                'Most of Odyssey works without an account, and when you use it that way we keep nothing at all. There is nothing to log into, nothing stored, and nothing to delete.',
                'Two things change that, and only if you choose them. Signing in creates an account so you can start a group trip or keep a plan. Joining a group trip and switching sharing on puts your current position where the others in that trip can see it.',
                'Even then we hold only where you are now — never where you have been. Each update replaces the last, so there is no trail of your movements anywhere in Odyssey, and no way for us to produce one.',
            ],
            'sections' => [
                [
                    'heading' => 'Using Odyssey without an account',
                    'body' => 'Searching, planning a day and exporting a PDF need no account and store nothing. Your approximate location and the words of your request are used to answer that one question and then let go. Answers are cached for about fifteen minutes under a one-way hash of a rounded location and the request text — a hash that holds no identifier of any kind and expires by itself. We cannot tell one anonymous visitor from another, and we do not try to.',
                ],
                [
                    'heading' => 'If you sign in',
                    'body' => 'Signing in is through Apple or Google, and it is needed only to host a group trip or to save a plan. Odyssey has no password for you to choose and no password of yours to lose: we never see one. From the provider we keep the identifier they use for you, your name, and your email address where they give us one — Apple in particular may send a relay address or none at all, and that is fine. We do not receive your Apple or Google password, contacts, photos, or anything else in those accounts.',
                ],
                [
                    'heading' => 'Group trips and sharing where you are',
                    'body' => 'A group trip is a link. Anyone holding it can open the trip, put in a name, and see the trip\'s map — so share it only with the people you mean to. Joining does not share your position: that is a separate switch, off until you turn it on, and turning it off erases the position we hold rather than merely hiding it. While it is on, your device sends its position every few seconds so the others in that trip see you move; it does this only while Odyssey is open on your screen, never in the background. We keep exactly one position per person and overwrite it each time, so nobody — not the host, not us, not anyone who ever got hold of our database — can reconstruct your route. A position we have not heard updated for a few minutes stops being shown at all.',
                ],
                [
                    'heading' => 'Saved plans',
                    'body' => 'If you are signed in you can ask Odyssey to keep a plan: its title and the stops you chose, so you can open it again on another device. Nothing is saved unless you press save, and you can delete any of them at any time.',
                ],
                [
                    'heading' => 'Plans you share as a link',
                    'body' => 'Sharing a plan makes a link that anyone holding it can open, with or without an account, so send it only to the people you mean to. Pressing Share is what asks us to keep it, and nothing is kept before that. We keep the plan\'s title, its date and travel mode, and each stop\'s name, kind, location and times. We do not keep where you started from or the route from there, and nothing in it says who shared it. The link stops working, and the plan is deleted, 30 days after you share it.',
                ],
                [
                    'heading' => 'What we never collect',
                    'body' => 'No advertising or analytics identifiers, no cross-site tracking, no device fingerprinting, no history of your searches, and no history of your movements. Nothing is sold, rented or shared with anyone for marketing. We do not build a profile of you, and the shape of what we store makes it impossible to build one after the fact.',
                ],
                [
                    'heading' => 'Lawful basis',
                    'body' => 'Answering a search uses your location because that is the service you asked for at that moment. An account exists to provide the features you signed in for. Sharing your position in a group trip rests on your consent: you give it by turning sharing on, and you withdraw it by turning sharing off, leaving the trip, or closing the app — each as easy as the other, and none of them harder than giving it in the first place. Your browser or phone asking whether to share location is a separate consent you give to your device, and you can withdraw it there at any time. Odyssey still works without location access: you can type a place instead.',
                ],
                [
                    'heading' => 'Who else sees it',
                    'body' => 'Your position in a group trip is visible to the other members of that trip, which is the point of it, and to nobody else. Answering a search means sending the search area and your request to the services under "Data and services" below: Google Maps Platform for places, addresses, opening hours, travel times and the map itself, and a large language model provider for interpreting the request and writing the descriptions — we ask that provider not to retain the request for training. Our servers and database are run for us by a hosting provider. All of them act as processors, under their own terms; none of them are sent your account details in order to answer a search.',
                ],
                [
                    'heading' => 'How long anything is kept',
                    'body' => 'A group trip and everything in it — the members, their names, their last positions — are deleted 30 days after the trip is created, automatically and whether or not anyone remembers. The host can end a trip sooner, which deletes it immediately, and leaving a trip removes you and your last position from it at once. Your account and saved plans stay until you delete them. A plan shared as a link is deleted 30 days after it is shared. Anonymous search answers expire from the cache in about fifteen minutes. Review text from venues is never cached or stored. Server logs record that a request happened, not what it contained: coordinates never appear in a URL or a log line.',
                ],
                [
                    'heading' => 'Your rights',
                    'body' => 'Under the GDPR and similar laws you may ask for access to, correction of, or erasure of your personal data, and may object to its processing or ask for it to be restricted or ported. You can do the important ones yourself, immediately and without asking us: turn sharing off, leave a trip, delete a saved plan, or delete your account — which erases the account, every trip you host, everyone\'s position inside those trips, and your saved plans, and cannot be undone. For anything else, write to us through the contact form at '.self::CONTACT_URL.'. You may also complain to your local data protection authority.',
                ],
                [
                    'heading' => 'Children',
                    'body' => 'Odyssey is not directed at children. If you are sharing a trip with someone under 16, remember that everyone holding the link can see where the sharers are; the link is the only key, so treat it like one.',
                ],
                [
                    'heading' => 'Changes and contact',
                    'body' => 'If this policy changes, the version here changes with it — it is served live rather than bundled, so what you are reading is current. For any privacy question, or to exercise any of the rights above, write to us through the contact form at '.self::CONTACT_URL.'. We will answer within one month, as the GDPR requires.',
                ],
            ],
        ];
    }

    /**
     * Cookies and local storage. ePrivacy covers both, so this describes what is actually
     * stored rather than the usual cookie boilerplate: there are no cookies to describe.
     *
     * @return array{summary: list<string>, items: list<array{name: string, kind: string, purpose: string, retention: string}>}
     */
    private static function cookies(): array
    {
        return [
            'summary' => [
                'Odyssey sets no cookies. There is no analytics, no advertising and no tracking of any kind, and nothing is shared with anyone for those purposes.',
                'A few things are kept on your device so the app behaves the way you left it — in local storage in your browser, or in the app\'s own settings on a phone. They stay on your device, are readable only by Odyssey, and are never sent anywhere except back to our own API as proof of who you are. Clearing your browser data, or the app\'s data, removes them and signs you out.',
                'The ones that only remember choices you made yourself are what the ePrivacy rules call strictly necessary, and no consent is required for them. The sign-in and trip passes are necessary to provide features you explicitly asked for. We tell you about all of them anyway.',
                'The map is loaded from Google Maps, and Google may set its own cookies or storage when it does. That is outside our control and is governed by Google\'s own privacy policy.',
            ],
            'items' => [
                [
                    'name' => 'odyssey.prefs',
                    'kind' => 'On your device · first-party',
                    'purpose' => 'Your display choices: search radius, kilometres or miles, °C or °F, the 12- or 24-hour clock, and walking or driving. Nothing about you or where you have been.',
                    'retention' => 'Until you clear your browser or app data.',
                ],
                [
                    'name' => 'odyssey.legal',
                    'kind' => 'On your device · first-party',
                    'purpose' => 'A copy of this notice and its version tag, so the About and Legal panels open instantly and work offline.',
                    'retention' => 'Until you clear your browser or app data.',
                ],
                [
                    'name' => 'Session token',
                    'kind' => 'On your device · first-party',
                    'purpose' => 'A short-lived anonymous token that lets the app call our API. While you are signed out it identifies a session rather than a person, and it is held only in memory.',
                    'retention' => 'Discarded when you close the tab or quit the app.',
                ],
                [
                    'name' => 'Sign-in token',
                    'kind' => 'On your device · first-party',
                    'purpose' => 'Only once you sign in. It stands in for your account so you are not asked to sign in again every hour. Deleting it, or signing out, ends the session.',
                    'retention' => '30 days, or until you sign out or clear your data.',
                ],
                [
                    'name' => 'Trip pass',
                    'kind' => 'On your device · first-party',
                    'purpose' => 'One per group trip you have joined. It is what tells the trip you are the person who already joined, so reloading the page does not add you to the map a second time. It carries no position and grants nothing beyond that one trip.',
                    'retention' => 'Until the trip expires, or you leave it or clear your data.',
                ],
            ],
        ];
    }

    /** @return list<array{heading: string, body: string}> */
    private static function disclaimer(): array
    {
        return [
            [
                'heading' => 'No warranty',
                'body' => 'Odyssey is provided as is and as available, without warranty of any kind, whether express or implied, including any implied warranty of merchantability, fitness for a particular purpose or non-infringement. We do not promise that it will be accurate, available or uninterrupted.',
            ],
            [
                'heading' => 'Information can be wrong',
                'body' => 'Opening hours, addresses, ratings, travel times and suggestions come from third-party sources and from automated language models. They may be incomplete, out of date or simply incorrect. Confirm opening hours, prices, access and suitability with the venue itself before you set out, and treat every time and distance shown here as an estimate rather than a promise.',
            ],
            [
                'heading' => 'Your decisions are your own',
                'body' => 'You are responsible for your own safety and for what you choose to do, where you travel and how you get there. Obey local laws, road rules and posted guidance, take sensible precautions, and do not use the app while driving or otherwise operating a vehicle.',
            ],
            [
                'heading' => 'Limitation of liability',
                'body' => 'To the maximum extent permitted by law, the authors of Odyssey accept no liability for any loss, damage, injury, cost, delay or inconvenience arising out of or connected with your use of the app or your reliance on anything it shows you, whether direct, indirect, incidental, special or consequential, and whether or not such loss was foreseeable.',
            ],
            [
                'heading' => 'No affiliation or endorsement',
                'body' => 'Odyssey is not affiliated with, endorsed by, sponsored by or acting on behalf of any venue, business or organisation it lists. Appearing in a result or a plan is not a recommendation, and names and trade marks belong to their respective owners.',
            ],
            [
                'heading' => 'Where local law says otherwise',
                'body' => 'Some jurisdictions do not allow the exclusion of certain warranties or the limitation of certain liabilities, so parts of the above may not apply to you. Nothing here excludes or limits any liability that cannot lawfully be excluded or limited, including liability for death or personal injury caused by negligence, or for fraud.',
            ],
        ];
    }

    /** @return list<array{name: string, detail: string}> */
    private static function attributions(): array
    {
        return [
            [
                'name' => 'Google Maps Platform',
                'detail' => 'Maps, places, addresses, opening hours, ratings, travel times and weather. Subject to Google’s own terms.',
            ],
            [
                'name' => 'Large language models',
                'detail' => 'Descriptions, summaries and day plans are generated automatically. Suggestions of what to try are checked against the venue’s own reviews before they are shown, and labelled with where they came from.',
            ],
        ];
    }
}
