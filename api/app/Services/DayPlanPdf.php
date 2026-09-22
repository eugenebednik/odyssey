<?php

namespace App\Services;

use App\Domain\LegalContent;
use Dompdf\Dompdf;
use Dompdf\Options;

/** Renders a day plan as a Nocturne-styled PDF. Everything shown is escaped client data. */
class DayPlanPdf
{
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
        $pdf->loadHtml(view('day-plan-pdf', [
            'plan' => $data['plan'],
            'locationLabel' => $data['locationLabel'] ?? null,
            'distance' => fn (int $meters) => self::distance($meters, $data['units']),
            'duration' => fn (int $minutes) => self::duration($minutes),
            'mapsUrl' => fn (array $stop) => self::mapsUrl($stop),
            'clock' => fn (string $time) => self::clock($time, $data['timeFormat'] ?? '24h'),
            'copyright' => LegalContent::toArray()['copyright'],
        ])->render(), 'UTF-8');
        $pdf->setPaper('A4');
        $pdf->render();

        return (string) $pdf->output();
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
        if ($format !== '12h') {
            return $time;
        }

        $hour = (int) substr($time, 0, 2) % 24;

        return sprintf('%d:%s %s', $hour % 12 === 0 ? 12 : $hour % 12, substr($time, 3, 2), $hour < 12 ? 'AM' : 'PM');
    }

    public static function duration(int $minutes): string
    {
        return $minutes < 60 ? $minutes.' min' : intdiv($minutes, 60).' h'.($minutes % 60 ? ' '.($minutes % 60).' min' : '');
    }
}
