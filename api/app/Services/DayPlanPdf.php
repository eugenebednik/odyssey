<?php

namespace App\Services;

use App\Domain\ClockFormat;
use App\Domain\LegalContent;
use Carbon\CarbonImmutable;
use Dompdf\Dompdf;
use Dompdf\Options;

/**
 * Renders a day plan as a PDF to print, or to read without a signal. It speaks as the Day screen
 * does. Everything shown is escaped client data.
 */
class DayPlanPdf
{
    /** What the clients send for a start that has no name. */
    private const NO_NAME = 'My day';

    /** @param array<string, mixed> $data validated DayPlanPdfRequest payload */
    public function render(array $data): string
    {
        $options = new Options;
        $options->setIsRemoteEnabled(false);   // never fetch anything while rendering
        $options->setIsPhpEnabled(false);
        $options->setIsJavascriptEnabled(false);
        $options->setDefaultFont('DejaVu Sans');
        $options->setChroot(resource_path('views'));

        $pdf = new Dompdf($options);
        $pdf->loadHtml(self::html($data), 'UTF-8');
        $pdf->setPaper('A4');
        $pdf->render();

        return (string) $pdf->output();
    }

    /** @param array<string, mixed> $data as for render() */
    public static function html(array $data): string
    {
        $label = $data['locationLabel'] ?? null;
        $place = $label === self::NO_NAME ? null : self::printable($label);

        return view('day-plan-pdf', [
            'plan' => $data['plan'],
            'date' => CarbonImmutable::parse($data['plan']['date'])->format('D, M j'),
            'place' => $place,
            // "SoHo" of "SoHo, New York", as on the Day screen.
            'start' => $place === null ? null : trim(preg_split('/,| · /u', $place)[0]),
            'distance' => fn (int $meters) => self::distance($meters, $data['units']),
            'duration' => fn (int $minutes) => self::duration($minutes),
            'mapsUrl' => fn (array $stop) => self::mapsUrl($stop),
            'clock' => fn (string $time) => self::clock($time, $data['timeFormat'] ?? '24h'),
            'printable' => fn (?string $text) => self::printable($text),
            'toTry' => fn (array $stop) => self::toTry($stop),
            'copyright' => LegalContent::toArray()['copyright'],
        ])->render();
    }

    /**
     * A name, an address or a sentence without the signs that cannot be printed: Chinese, Japanese,
     * Korean, Thai and others are not in the font and would be empty boxes, and Arabic and Hebrew
     * would come out back to front. Null when no words are left; the link to the place is still there.
     */
    public static function printable(?string $text): ?string
    {
        // The blocks are named as well as the scripts: "ー" of the Japanese letters and "㈱" belong to none.
        $kept = preg_replace(
            ['/[^\p{Latin}\p{Greek}\p{Cyrillic}\p{Armenian}\p{Georgian}\p{Common}\p{Inherited}]|[\x{2FF0}-\x{33FF}\x{FE30}-\x{FE4F}\x{FF00}-\x{FFEF}\x{1F000}-\x{1FAFF}]/u',
                '/\(\s*\)/', '/\s{2,}/u', '/(?:\s*,){2,}/', '/\s+(?=[.,;:!?](?:\s|$))/u',
                '/^(?:[\s,;:·]|[-–—]\s)+|(?:[\s,;:·]|\s[-–—])+$/u', '/^\(([^()]+)\)$/u'],
            ['', '', ' ', ',', '', '', '$1'], (string) $text,
        ) ?? '';

        return $kept !== '' && ($kept === $text || preg_match('/\p{L}/u', $kept) === 1) ? $kept : null;
    }

    /**
     * What to try at a stop, as far as it can be printed.
     *
     * @param  array<string, mixed>  $stop
     * @return list<array{name: string, source: string}>
     */
    private static function toTry(array $stop): array
    {
        $printable = array_map(fn (array $item) => [...$item, 'name' => self::printable($item['name'])], $stop['tryThis'] ?? []);

        return array_values(array_filter($printable, fn (array $item) => $item['name'] !== null));
    }

    /**
     * A Google Maps link built only from validated numbers and the place id, so
     * nothing a client sends can turn it into an arbitrary URL.
     *
     * @param  array<string, mixed>  $stop
     */
    public static function mapsUrl(array $stop): ?string
    {
        $lat = $stop['location']['lat'] ?? null;
        $lng = $stop['location']['lng'] ?? null;
        if (! is_numeric($lat) || ! is_numeric($lng)) {
            return null;
        }

        $url = 'https://www.google.com/maps/search/?api=1&query='.rawurlencode(sprintf('%.6F,%.6F', $lat, $lng));
        $id = (string) ($stop['id'] ?? '');

        // Real Google place ids make the link open the venue itself, not just a pin.
        return preg_match('/^[A-Za-z0-9_-]{10,}$/', $id) && ! str_starts_with($id, 'mock-')
            ? $url.'&query_place_id='.rawurlencode($id)
            : $url;
    }

    public static function distance(int $meters, string $units): string
    {
        if ($units === 'imperial') {
            $miles = $meters / 1609.344;

            return $miles < 0.1 ? (int) (round($meters * 3.28084 / 10) * 10).' ft' : number_format($miles, 1).' mi';
        }

        return $meters < 1000 ? $meters.' m' : number_format($meters / 1000, 1).' km';
    }

    /** "14:05" stays as is in 24-hour format, or becomes "2:05 PM". */
    public static function clock(string $time, string $format): string
    {
        return ClockFormat::time($time, $format);
    }

    public static function duration(int $minutes): string
    {
        return $minutes < 60 ? $minutes.' min' : intdiv($minutes, 60).' h'.($minutes % 60 ? ' '.($minutes % 60).' min' : '');
    }
}
