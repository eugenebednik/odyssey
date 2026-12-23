<?php

use App\Domain\LegalContent;
use Illuminate\Support\Carbon;

it('serves the notice without a token', function () {
    $response = $this->getJson('/v1/legal')->assertOk()->assertJsonStructure([
        'app', 'tagline', 'authors', 'year', 'copyright',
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
        ->toContain('Lawful basis', 'Who else sees it', 'How long anything is kept', 'Your rights');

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

it('is cacheable for a day and revalidates for free', function () {
    $response = $this->getJson('/v1/legal')->assertOk();
    $etag = $response->headers->get('ETag');

    expect($response->headers->get('Cache-Control'))->toContain('public')->toContain('max-age=86400')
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
        ->toBe(['odyssey.prefs', 'odyssey.day', 'odyssey.legal', 'Session token', 'Sign-in token', 'Trip pass', 'The trip you left', 'cf_clearance']);

    foreach ($cookies['items'] as $item) {
        expect($item['kind'])->not->toBeEmpty()->and($item['purpose'])->not->toBeEmpty()->and($item['retention'])->not->toBeEmpty();
    }
});
