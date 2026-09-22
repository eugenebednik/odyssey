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
            'about' => self::about(),
            'privacy' => self::privacy(),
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

    /** @return list<string> */
    private static function privacy(): array
    {
        return [
            'Odyssey has no accounts and keeps no personal data. There is no profile, no history and no advertising.',
            'Your location and your request are used to answer the question in front of you. Searches are cached for a short time under a one-way hash of the rounded location and the request text, so a repeated search can be answered without asking the same question again. Nothing in that cache identifies you, and it expires on its own.',
            'Answering a search means sending the request and the surrounding area to the services listed below.',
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
