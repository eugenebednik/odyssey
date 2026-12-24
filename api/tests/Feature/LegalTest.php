<?php

use App\Domain\LegalContent;
use Illuminate\Support\Carbon;

it('serves the notice without a token', function () {
    $response = $this->getJson('/v1/legal')->assertOk()->assertJsonStructure([
        'app', 'tagline', 'authors', 'updated', 'year', 'copyright',
        'about',
        'privacy' => ['summary', 'sections' => [['heading', 'body']]],
        'cookies' => ['summary', 'items' => [['name', 'kind', 'purpose', 'retention']]],
        'disclaimer' => [['heading', 'body']],
        'attributions' => [['name', 'detail']],
    ]);

    expect($response->json('authors'))->toBe(['Roman Javadyan', 'Eugene Bednik'])
        ->and($response->json('about'))->not->toBeEmpty()
        ->and(collect($response->json('disclaimer'))->pluck('heading'))
        ->toContain('No warranty', 'Limitation of liability', 'Where local law says otherwise');
});

it('keeps the copyright year current without anyone editing it', function () {
    Carbon::setTestNow('2031-01-01 00:05:00');

    expect(LegalContent::toArray()['copyright'])
        ->toBe('© 2031 Roman Javadyan and Eugene Bednik. All rights reserved.')
        ->and(LegalContent::toArray()['year'])->toBe(2031);
});

it('names both authors in the about text', function () {
    expect(implode(' ', LegalContent::toArray()['about']))->toContain('Roman Javadyan and Eugene Bednik');
});

it('states the privacy basics plainly', function () {
    $privacy = LegalContent::toArray()['privacy'];
    $all = implode(' ', $privacy['summary']).' '.implode(' ', array_column($privacy['sections'], 'body'));

    // Anonymous use is still the default, and the policy has to lead with that.
    expect(implode(' ', $privacy['summary']))
        ->toContain('without an account')
        ->toContain('keep nothing at all');

    // The promise the schema is built around: a position is overwritten, never appended to.
    // If a movement history is ever added, this assertion is the thing that should stop it.
    expect($all)->toContain('never where you have been')
        ->toContain('no trail of your movements');

    // The headings the GDPR expects a policy to answer.
    expect(array_column($privacy['sections'], 'heading'))
        ->toContain('Why we may use it', 'Who else sees it', 'How long anything is kept', 'Your rights');

    // Group trips are the reason any of this is stored, so they are described, not implied.
    expect($all)->toContain('30 days')
        ->toContain('withdraw it by turning sharing off')
        ->toContain('delete your account');

    // A policy with no contact route is not a policy: the contact form appears where rights are claimed.
    expect(LegalContent::toArray()['contactUrl'])->toBe('https://eugenebednik.com/#contact');
    expect(collect($privacy['sections'])->firstWhere('heading', 'Your rights')['body'])->toContain('https://eugenebednik.com/#contact');
    expect(collect($privacy['sections'])->firstWhere('heading', 'Changes and contact')['body'])->toContain('https://eugenebednik.com/#contact');

    // The route is a form, not a mailbox: nothing the API serves here holds an email address.
    expect(json_encode(LegalContent::toArray(), JSON_UNESCAPED_SLASHES | JSON_UNESCAPED_UNICODE))
        ->not->toMatch('/[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+\.[A-Za-z]{2,}/')
        ->not->toContain('mailto:');

    expect($all)->toContain('GDPR')
        ->toContain('data protection authority')
        ->toContain('never cached or stored');   // review text
});

it('may be kept, but is asked for again each time, which is free', function () {
    $response = $this->getJson('/v1/legal')->assertOk();
    $etag = $response->headers->get('ETag');

    expect($response->headers->get('Cache-Control'))->toContain('public')->toContain('no-cache')->not->toContain('max-age')->not->toContain('stale')
        ->and($etag)->toMatch('/^"[a-f0-9]{32}"$/');

    $revalidated = $this->getJson('/v1/legal', ['If-None-Match' => $etag])->assertStatus(304);

    expect($revalidated->getContent())->toBe('')
        ->and($revalidated->headers->get('Cache-Control'))->toContain('public');
});

it('still refuses to let anything with a location be stored', function () {
    foreach (['/v1/venues/search' => searchBody(), '/v1/context' => ['location' => ['lat' => 1, 'lng' => 1], 'localTime' => '2026-09-20T14:20']] as $path => $body) {
        $response = $this->postJson($path, $body, bearer());

        expect($response->headers->get('Cache-Control'))->toContain('no-store');
    }

    expect($this->getJson('/healthz')->headers->get('Cache-Control'))->toContain('no-store');
});

it('says where a day is kept, for how long, and how to be rid of it', function () {
    $legal = LegalContent::toArray();
    $kept = collect($legal['privacy']['sections'])->firstWhere('heading', 'The day kept on your own device')['body'];

    expect($kept)->toContain('where it starts, which can be where you are')
        ->toContain('end of the day after the one it is for')->toContain('never longer than 30 days')
        ->toContain('Clear my day')->toContain('Signing out and deleting your account remove it too')
        ->toContain('leave it out of the phone\'s backups')
        ->toContain('The words of your searches, the lists of results and the positions of people in a group trip are not kept')
        ->and(implode(' ', $legal['privacy']['summary']))->toContain('stay in your own browser, or on your own phone')
        ->and(implode(' ', $legal['about']))->toContain('stay in your own browser, or on your own phone')
        ->and(collect($legal['cookies']['items'])->firstWhere('name', 'odyssey.day')['retention'])->toContain('never longer than 30 days');
});

it('says when everyone goes off the map of a trip, and when the trip is deleted', function () {
    $legal = LegalContent::toArray();
    $section = fn (string $heading) => collect($legal['privacy']['sections'])->firstWhere('heading', $heading)['body'];

    expect($section('Group trips and sharing where you are'))
        ->toContain('stops by itself the moment the trip is over, for everyone at once: from then on nobody is shown')
        ->toContain('erased within a few minutes, or a few hours later at most if one of our servers has a problem')
        ->toContain('Whoever starts the trip sets the last day')->toContain('puts nobody back on the map')
        ->and($section('How long anything is kept'))->toContain('deleted 30 days after its last day')
        // The API sleeps while nobody uses it, so "at that moment" would not be true of the erasing.
        ->toContain('erased at once when you turn sharing off')->toContain('In both cases it is erased within a few minutes, or a few hours later at most if one of our servers has a problem')
        ->toContain('A trip without a last day')->toContain('deleted 30 days after it was started')
        ->and(implode(' ', $legal['about']))->toContain('nobody is shown on the map any more, and 30 days later the trip deletes itself')
        ->and(collect($legal['cookies']['items'])->firstWhere('name', 'Trip pass')['retention'])->toContain('30 days after its last day')
        ->and(json_encode($legal))->not->toContain('30 days after the trip is created')->not->toContain('Trips last 30 days');
});

it('says who runs the model and what becomes of a request there', function () {
    // The sentence is about the provider in use. Another one has other terms, and needs another sentence.
    expect(collect(LegalContent::toArray()['privacy']['sections'])->firstWhere('heading', 'Who else sees it')['body'])
        ->toContain('run by Anthropic')->toContain('may not use your request to train its models')->toContain('deletes it within 30 days')
        ->not->toContain('we ask that provider');
});

it('says what Google gets, that it answers for that itself, and that its terms count for the maps', function () {
    $legal = LegalContent::toArray();
    $section = fn (string $heading) => collect($legal['privacy']['sections'])->firstWhere('heading', $heading)['body'];

    // Google's terms for the maps make it a controller of its own, never a processor of ours, and
    // ask for the last sentence in our terms. The phone apps carry a component of Google's.
    expect($section('Who else sees it'))->toContain('Anthropic, the hosting provider and Cloudflare do this work for us')->not->toContain('controller')
        ->and($section('What Google gets'))->toContain('the law calls it a controller')->toContain('policies.google.com/privacy')
        ->toContain('your position when Odyssey works out your way to the next stop')->toContain('In the phone apps the map is a component made by Google')
        ->and($section('What we never collect'))->toContain('"What Google gets" says which')
        ->and(collect($legal['disclaimer'])->firstWhere('heading', 'Google Maps')['body'])
        ->toContain('Google Maps/Google Earth Additional Terms of Service')->toContain('Google Privacy Policy');
});

it('does not promise that what was deleted is gone from the safety copies too', function () {
    // The hosting provider keeps a daily copy of the database for 30 days: docs/hosting.md.
    expect(collect(LegalContent::toArray()['privacy']['sections'])->firstWhere('heading', 'How long anything is kept')['body'])
        ->toContain('Once a day a safety copy')->toContain('until they are 30 days old');
});

it('no longer offers to save a plan to an account', function () {
    $legal = LegalContent::toArray();

    expect(array_column($legal['privacy']['sections'], 'heading'))->not->toContain('Saved plans')
        ->and(strtolower(json_encode($legal, JSON_UNESCAPED_UNICODE)))->not->toContain('saved plan')->not->toContain('save a plan')
        ->and(collect($legal['privacy']['sections'])->firstWhere('heading', 'If you sign in')['body'])
        ->toContain('needed only to start a group trip')->toContain('choose Your account, then Delete my account');
});

it('describes storage truthfully: no cookies of our own, the one Cloudflare may set, and what is kept on the device', function () {
    $cookies = LegalContent::toArray()['cookies'];
    $summary = implode(' ', $cookies['summary']);

    expect($summary)->toContain('sets no cookies')
        ->toContain('no analytics')
        ->toContain('strictly necessary')
        // Google is a third party and gets named rather than glossed over.
        ->toContain('Google')
        ->toContain('Cloudflare')->toContain('may set a security cookie');

    // Every durable thing Odyssey puts on a device is listed here, including those that
    // arrived with accounts and group trips, and the one cookie that is not ours.
    expect(array_column($cookies['items'], 'name'))
        ->toBe(['odyssey.prefs', 'odyssey.day', 'odyssey.legal', 'Session token', 'Sign-in token', 'Trip pass', 'The trip you left', 'vue-router:scroll', 'cf_clearance']);

    foreach ($cookies['items'] as $item) {
        expect($item['kind'])->not->toBeEmpty()->and($item['purpose'])->not->toBeEmpty()->and($item['retention'])->not->toBeEmpty();
    }
});

it('gets a new date with every change of the texts', function () {
    // The clients show their own copy when it is newer than the one they are sent, by this date. If
    // this fails you changed the texts: set LegalContent::UPDATED to today, run
    // `php scripts/sync-legal.php`, and then put the new fingerprint here.
    $texts = collect(LegalContent::toArray())->except('year', 'copyright')->all();

    expect([LegalContent::UPDATED, substr(hash('sha256', json_encode($texts)), 0, 16)])->toBe(['2026-12-25', 'ce0f4106e11e383f']);
});

it('is the same in the copy each client ships with', function (string $path, Closure $read) {
    $source = @file_get_contents(base_path("../$path"));
    if ($source === false) {
        $this->markTestSkipped('Only this folder is here.');
    }

    // Behind? Run `php scripts/sync-legal.php`. The copyright year is each client's own business.
    $texts = fn (array $legal) => array_diff_key($legal, ['year' => 0, 'copyright' => 0]);
    expect($texts(json_decode($read($source), true, 512, JSON_THROW_ON_ERROR)))->toBe($texts(LegalContent::toArray()));
})->with([
    'website' => ['web/app/lib/legalBundle.ts', fn (string $source) => explode('BUNDLED_LEGAL: LegalContent = ', $source)[1]],
    'iPhone' => ['ios/OdysseyKit/Sources/OdysseyKit/Legal.swift', fn (string $source) => explode('"""#', explode('bundledJSON = #"""', $source)[1])[0]],
    'Android' => ['android/core/src/main/resources/com/eugenebednik/odyssey/core/legal-bundled.json', fn (string $source) => $source],
]);
