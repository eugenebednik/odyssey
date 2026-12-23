<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>Odyssey — day plan</title>
<style>
    /* The bottom margin is the band the fixed footer sits in; content never flows into it. */
    @page { margin: 0 0 32pt 0; }
    * { box-sizing: border-box; }
    body { margin: 0; font-family: "DejaVu Sans", sans-serif; font-size: 10.5pt; color: #e9e9ed; }
    /* Fixed boxes are placed inside the page margins, so the background is pulled past the
       bottom margin to keep the footer band dark instead of leaving a white strip. */
    .page-bg { position: fixed; top: 0; left: 0; right: 0; bottom: -48pt; background: #12141f; }
    .hair { height: 1px; background: #9184d9; }
    .wrap { position: relative; padding: 34pt 42pt 6pt; }
    .mono { font-family: "DejaVu Sans Mono", monospace; font-size: 7.5pt; letter-spacing: 1.2pt; text-transform: uppercase; color: #75798c; }
    .accent { color: #9184d9; }
    .brand { font-size: 13pt; color: #e9e9ed; }
    .ring { display: inline-block; width: 11pt; height: 11pt; border: 1.5pt solid #9184d9; border-radius: 50%; margin-right: 6pt; vertical-align: -2pt; }
    h1 { font-size: 21pt; font-weight: normal; margin: 16pt 0 6pt; line-height: 1.2; letter-spacing: -0.3pt; }
    .lede { color: #b2b6ca; font-size: 10.5pt; line-height: 1.5; margin: 0 0 18pt; }
    table { width: 100%; border-collapse: separate; }
    .tiles { border-spacing: 7pt 0; margin: 0 -7pt 20pt; }
    .tile { background: #1b1d2b; border: 1px solid #2b2e40; border-radius: 9pt; padding: 10pt 12pt; width: 25%; }
    .tile .value { font-size: 14pt; margin-top: 4pt; color: #e9e9ed; }
    .stops { border-spacing: 0 7pt; }
    .stop td { background: #1b1d2b; border-top: 1px solid #2b2e40; border-bottom: 1px solid #2b2e40; padding: 11pt 10pt; vertical-align: top; }
    .stop td.first { border-left: 1px solid #2b2e40; border-radius: 10pt 0 0 10pt; width: 40pt; text-align: center; }
    .stop td.last { border-right: 1px solid #2b2e40; border-radius: 0 10pt 10pt 0; width: 128pt; text-align: right; }
    .badge { display: inline-block; width: 22pt; height: 15.5pt; padding-top: 6.5pt; line-height: 1; border-radius: 7pt; border: 1px solid #9184d9; color: #d2cefd; font-family: "DejaVu Sans Mono", monospace; font-size: 8.5pt; }
    .name { font-size: 12pt; color: #e9e9ed; }
    .kind { color: #9397ab; font-size: 9pt; margin-top: 2pt; }
    .known { color: #d2cefd; font-size: 9.5pt; margin-top: 6pt; line-height: 1.4; }
    .src { color: #75798c; font-size: 8pt; }
    .addr { color: #cfd3e5; font-size: 9.5pt; margin-top: 5pt; line-height: 1.4; }
    .link { margin-top: 3pt; font-size: 8.5pt; }
    .link a { color: #9184d9; text-decoration: none; }
    .note { color: #b2b6ca; font-size: 9.5pt; line-height: 1.45; margin-top: 6pt; }
    .warn { color: #e4c78a; font-size: 9pt; margin-top: 5pt; }
    .time { font-size: 12pt; color: #d2cefd; }
    .leg { color: #75798c; font-size: 8.5pt; padding: 0 0 0 52pt; }
    /* Fixed, so it sits at the foot of every page instead of spilling onto a new one. */
    .cr { color: #4a4d5a; }
    .foot { position: fixed; left: 42pt; right: 42pt; bottom: 16pt; color: #595d6c; font-size: 8pt; line-height: 1.4; }
</style>
</head>
<body>
<div class="page-bg"></div>
<div class="hair"></div>
<div class="wrap">
    <table><tr>
        <td class="brand"><span class="ring"></span>Odyssey</td>
        <td style="text-align:right" class="mono"><span class="accent">Day plan</span> &nbsp;·&nbsp; {{ $plan['date'] }}</td>
    </tr></table>

    <h1>{{ $locationLabel ? 'Your day around '.$locationLabel : 'Your day' }}</h1>
    @if (! empty($plan['headline']))<p class="lede">{{ $plan['headline'] }}</p>@endif


    <table class="tiles"><tr>
        <td class="tile"><div class="mono">Start → back</div><div class="value" style="font-size:12pt; white-space:nowrap; padding-top:1.5pt">{{ $clock($plan['startTime']) }} → {{ $clock($plan['endTime']) }}</div></td>
        <td class="tile"><div class="mono">Total</div><div class="value">{{ $duration($plan['totalMinutes']) }}</div></td>
        <td class="tile"><div class="mono">{{ $plan['mode'] === 'drive' ? 'Driving' : 'Walking' }}</div><div class="value">{{ $duration($plan['travelMinutes']) }}</div></td>
        <td class="tile"><div class="mono">Distance</div><div class="value">{{ $distance($plan['distanceMeters']) }}</div></td>
    </tr></table>

    <div class="mono accent" style="margin-bottom:4pt">Route · {{ count($plan['stops']) }} {{ count($plan['stops']) === 1 ? 'stop' : 'stops' }}, ending where you started</div>

    <table class="stops">
    @foreach ($plan['stops'] as $stop)
        <tr><td colspan="3" class="leg">{{ $plan['mode'] === 'drive' ? 'Drive' : 'Walk' }} {{ $duration($stop['travelMinutes']) }} · {{ $distance($stop['distanceMeters']) }}</td></tr>
        <tr class="stop">
            <td class="first"><span class="badge">{{ str_pad((string) $stop['order'], 2, '0', STR_PAD_LEFT) }}</span></td>
            <td>
                <div class="name">{{ $stop['name'] }}</div>
                @if (! empty($stop['kind']))<div class="kind">{{ $stop['kind'] }}</div>@endif
                @if (! empty($stop['knownFor']))<div class="known"><span class="mono accent">Known for</span> &nbsp;{{ $stop['knownFor'] }}</div>@endif
                @if (! empty($stop['tryThis']))<div class="known"><span class="mono accent">Try</span> &nbsp;{{ implode(' · ', array_column($stop['tryThis'], 'name')) }} <span class="src">— {{ in_array('reviews', array_column($stop['tryThis'], 'source'), true) ? 'praised in visitor reviews' : 'widely known' }}</span></div>@endif
                @if (! empty($stop['address']))<div class="addr">{{ $stop['address'] }}</div>@endif
                @if ($mapsUrl($stop))<div class="link"><a href="{{ $mapsUrl($stop) }}">Open in Google Maps ›</a></div>@endif
                @if (! empty($stop['note']))<div class="note">{{ $stop['note'] }}</div>@endif
                @if (! empty($stop['warning']))<div class="warn">{{ $stop['warning'] }}</div>@endif
            </td>
            <td class="last">
                <div class="time">{{ $clock($stop['arrive']) }} – {{ $clock($stop['depart']) }}</div>
                <div class="mono" style="margin-top:4pt">{{ $duration($stop['dwellMinutes']) }} here</div>
            </td>
        </tr>
    @endforeach
        <tr><td colspan="3" class="leg">{{ $plan['mode'] === 'drive' ? 'Drive' : 'Walk' }} back {{ $duration($plan['returnLeg']['travelMinutes']) }} · {{ $distance($plan['returnLeg']['distanceMeters']) }} — home by {{ $clock($plan['returnLeg']['arrive']) }}</td></tr>
    </table>

</div>
<div class="foot">
    Times are estimates from today's published opening hours — check before you set out.
    <span class="cr">{{ $copyright }}</span>
</div>
</body>
</html>
