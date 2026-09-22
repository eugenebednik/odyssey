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

    /** Where privacy requests and GDPR rights requests go. */
    public const CONTACT_EMAIL = 'zaedra.eve@gmail.com';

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
            'contactEmail' => self::CONTACT_EMAIL,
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
                'Odyssey has no accounts, no profiles and no advertising, and it stores no personal data about you. There is nothing to log into and nothing to delete.',
                'It needs two things to answer a question: roughly where you are, and what you asked for. Both are used for that answer and then let go.',
            ],
            'sections' => [
                [
                    'heading' => 'What is collected, and why',
                    'body' => 'Your approximate location — from your device, or whatever place you type in — and the words of your request, plus your device clock and the display choices you make. These exist to answer the question in front of you: to find what is open near you at the time you picked, and to order a route between the places you choose. Nothing is collected for any other purpose.',
                ],
                [
                    'heading' => 'What is not collected',
                    'body' => 'No name, email address, phone number, account or password. No advertising or analytics identifiers, no cross-site tracking, no device fingerprinting, and no history of your searches or your movements. We cannot tell one visitor from another, and we do not try to.',
                ],
                [
                    'heading' => 'Lawful basis',
                    'body' => 'Processing your location and request is necessary to deliver the service you have asked for at the moment you ask for it. Where consent is the appropriate basis — for example your browser or phone asking whether to share your location — you give it to your device, and you can withdraw it there at any time. Odyssey works without location access: you can type a place instead.',
                ],
                [
                    'heading' => 'Who else sees it',
                    'body' => 'Answering a search means sending the search area and your request to the services listed under "Data and services" below: Google Maps Platform for places, addresses, opening hours, travel times and the map itself, and a large language model provider for interpreting the request and writing the descriptions. They act as processors for that request and are bound by their own terms; we ask the model provider not to retain the request for training. Nothing is sold, rented or shared with anyone for marketing.',
                ],
                [
                    'heading' => 'How long anything is kept',
                    'body' => 'Answers are cached briefly — around fifteen minutes — under a one-way hash of a rounded location and the request text, so that repeating a search does not repeat the work. That cache holds no identifier of any kind and expires by itself. Review text from venues is never cached or stored. Server logs record that a request happened, not what it contained: coordinates never appear in a URL or a log line.',
                ],
                [
                    'heading' => 'Your rights',
                    'body' => 'Under the GDPR and similar laws you may ask for access to, correction of, or erasure of your personal data, and may object to its processing or ask for it to be restricted or ported. Requests go to '.self::CONTACT_EMAIL.'. Because Odyssey holds nothing that identifies you, there is in practice nothing for us to hand over, correct or erase. The display choices kept in your browser are removed whenever you clear your browser data, and you can revoke location access in your browser or phone settings. You may also complain to your local data protection authority.',
                ],
                [
                    'heading' => 'Children',
                    'body' => 'Odyssey is not directed at children and asks for no personal information from anyone, of any age.',
                ],
                [
                    'heading' => 'Changes and contact',
                    'body' => 'If this policy changes, the version here changes with it — it is served live rather than bundled, so what you are reading is current. For any privacy question, or to exercise any of the rights above, write to '.self::CONTACT_EMAIL.'. We will answer within one month, as the GDPR requires.',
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
                'Two things are kept on your device so the app behaves the way you left it — in local storage in your browser, or in the app\'s own settings on a phone. Both stay on your device, are readable only by Odyssey, and are never sent to us. Clearing your browser data, or the app\'s data, removes them.',
                'Because these only remember choices you made yourself, they are what the ePrivacy rules call strictly necessary, and no consent is required for them. We tell you about them anyway.',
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
                    'kind' => 'In memory only',
                    'purpose' => 'A short-lived anonymous token that lets the app call our API. It is held in memory, never written to disk, and identifies a session rather than a person.',
                    'retention' => 'Discarded when you close the tab or quit the app.',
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
