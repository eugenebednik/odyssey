<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>Odyssey — day plan</title>
<style>
    /* Made to be printed: dark on white, the accent only as lines and small words. The bottom margin
       is the band the footer sits in, and nothing else is ever put there. */
    @page { margin: 34pt 42pt 66pt; }
    * { box-sizing: border-box; }
    body { margin: 0; font-family: "DejaVu Sans", sans-serif; font-size: 10.5pt; color: #1b1d2b; word-wrap: break-word; }
    .mono { font-family: "DejaVu Sans Mono", monospace; font-size: 7.5pt; letter-spacing: 1.2pt; text-transform: uppercase; color: #5a5e72; }
    .accent { color: #5b4fb3; }
    .brand { font-size: 13pt; }
    .ring { display: inline-block; width: 11pt; height: 11pt; border: 1.5pt solid #5b4fb3; border-radius: 50%; margin-right: 6pt; vertical-align: -2pt; }
    h1 { font-size: 21pt; font-weight: normal; margin: 16pt 0 6pt; line-height: 1.2; letter-spacing: -0.3pt; }
    .lede { color: #45485a; font-size: 10.5pt; line-height: 1.5; margin: 0 0 18pt; }
    table { width: 100%; border-collapse: separate; border-spacing: 0; }
    .tiles { width: 525pt; border-spacing: 7pt 0; margin: 0 -7pt 18pt; }
    .tile { border: 1px solid #c9ccda; border-radius: 9pt; padding: 10pt 12pt; width: 33%; }
    .tile .value { font-size: 14pt; margin-top: 4pt; }
    .ends { font-size: 12pt; margin: 0; }
    /* The way to a stop and the stop: a page never ends between the two. */
    .step { page-break-inside: avoid; }
    .leg { color: #5a5e72; font-size: 9pt; padding: 8pt 0 7pt 14pt; }
    /* Fixed, or one very long word in the middle pushes the times off the paper. The widths are in
       percent because dompdf reads no others in a fixed table. */
    .card { table-layout: fixed; }
    .stop td { border-top: 1px solid #c9ccda; border-bottom: 1px solid #c9ccda; padding: 11pt 10pt; vertical-align: top; }
    .stop td.first { border-left: 1px solid #c9ccda; border-radius: 10pt 0 0 10pt; width: 13%; text-align: center; }
    .stop td.last { border-right: 1px solid #c9ccda; border-radius: 0 10pt 10pt 0; width: 31%; text-align: right; }
    .badge { display: inline-block; width: 22pt; height: 15.5pt; padding-top: 6.5pt; line-height: 1; border-radius: 7pt; border: 1px solid #5b4fb3; color: #5b4fb3; font-family: "DejaVu Sans Mono", monospace; font-size: 8.5pt; }
    .name { font-size: 12pt; }
    .kind { color: #5a5e72; font-size: 9pt; margin-top: 2pt; }
    .known { font-size: 9.5pt; margin-top: 6pt; line-height: 1.4; }
    .src { color: #5a5e72; font-size: 8pt; }
    .addr { font-size: 9.5pt; margin-top: 5pt; line-height: 1.4; }
    .link { margin-top: 3pt; font-size: 8.5pt; }
    .link a { color: #5b4fb3; text-decoration: none; }
    .note { color: #45485a; font-size: 9.5pt; line-height: 1.45; margin-top: 6pt; }
    .warn { color: #85530a; font-size: 9pt; margin-top: 5pt; }
    .time { font-size: 11.5pt; white-space: nowrap; }
    /* Fixed, so it is at the foot of every page. It hangs below the content, in the page margin. */
    .foot { position: fixed; left: 0; right: 0; bottom: -46pt; height: 30pt; color: #5a5e72; font-size: 8pt; line-height: 1.4; }
</style>
</head>
<body>
<div class="foot">Times are estimates from the published opening hours. Check before you set out.<br>{{ $copyright }}</div>
<table><tr>
    <td class="brand"><span class="ring"></span>Odyssey</td>
    <td style="text-align:right">{{ $date }}</td>
</tr></table>

<h1>{{ $place === null ? 'Your day' : 'Your day around '.$place }}</h1>
@if ($headline = $printable($plan['headline'] ?? null))<p class="lede">{{ $headline }}</p>@endif

<table class="tiles"><tr>
    <td class="tile"><div class="mono">In all</div><div class="value">{{ $duration($plan['totalMinutes']) }}</div></td>
    <td class="tile"><div class="mono">{{ $plan['mode'] === 'drive' ? 'Driving' : 'Walking' }}</div><div class="value">{{ $duration($plan['travelMinutes']) }}</div></td>
    <td class="tile"><div class="mono">Distance</div><div class="value">{{ $distance($plan['distanceMeters']) }}</div></td>
</tr></table>

<p class="ends">Leave {{ $start === null ? '' : $start.' ' }}at {{ $clock($plan['startTime']) }}</p>

@foreach ($plan['stops'] as $stop)
<div class="step">
    <div class="leg">{{ $plan['mode'] === 'drive' ? 'Drive' : 'Walk' }} {{ $duration($stop['travelMinutes']) }} · {{ $distance($stop['distanceMeters']) }}</div>
    <table class="card"><tr class="stop">
        <td class="first"><span class="badge">{{ $stop['order'] }}</span></td>
        <td>
            <div class="name">{{ $printable($stop['name']) ?? $printable($stop['kind'] ?? null) ?? 'Stop '.$stop['order'] }}</div>
            @if ($kind = $printable($stop['kind'] ?? null))<div class="kind">{{ $kind }}</div>@endif
            @if ($known = $printable($stop['knownFor'] ?? null))<div class="known"><span class="mono accent">Known for</span> &nbsp;{{ $known }}</div>@endif
            @if ($try = $toTry($stop))<div class="known"><span class="mono accent">Try</span> &nbsp;{{ implode(' · ', array_column($try, 'name')) }} <span class="src">({{ in_array('reviews', array_column($try, 'source'), true) ? 'praised in visitor reviews' : 'widely known' }})</span></div>@endif
            @if ($address = $printable($stop['address'] ?? null))<div class="addr">{{ $address }}</div>@endif
            @if ($mapsUrl($stop))<div class="link"><a href="{{ $mapsUrl($stop) }}">Open in Google Maps ›</a></div>@endif
            @if ($note = $printable($stop['note'] ?? null))<div class="note">{{ $note }}</div>@endif
            @if (! empty($stop['warning']))<div class="warn">{{ $stop['warning'] }}</div>@endif
        </td>
        <td class="last">
            <div class="time">{{ $clock($stop['arrive']) }} – {{ $clock($stop['depart']) }}</div>
            <div class="kind" style="margin-top:4pt">{{ $duration($stop['dwellMinutes']) }} here</div>
        </td>
    </tr></table>
</div>
@endforeach

<div class="step">
    <div class="leg">{{ $plan['mode'] === 'drive' ? 'Drive' : 'Walk' }} {{ $duration($plan['returnLeg']['travelMinutes']) }} · {{ $distance($plan['returnLeg']['distanceMeters']) }}</div>
    <p class="ends">Back {{ $start === null ? 'at the start' : 'in '.$start }} at {{ $clock($plan['returnLeg']['arrive']) }}</p>
</div>
</body>
</html>
