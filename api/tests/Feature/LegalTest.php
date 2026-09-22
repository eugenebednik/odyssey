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

    expect(implode(' ', $privacy['summary']))->toContain('no accounts')->toContain('stores no personal data');

    // The headings the GDPR expects a policy to answer.
    expect(array_column($privacy['sections'], 'heading'))
        ->toContain('What is collected, and why', 'Lawful basis', 'Who else sees it', 'How long anything is kept', 'Your rights');

    // A policy with no contact route is not a policy: the address appears where rights are claimed.
    expect(LegalContent::toArray()['contactEmail'])->toBe('zaedra.eve@gmail.com');
    expect(collect($privacy['sections'])->firstWhere('heading', 'Your rights')['body'])->toContain('zaedra.eve@gmail.com');
    expect(collect($privacy['sections'])->firstWhere('heading', 'Changes and contact')['body'])->toContain('zaedra.eve@gmail.com');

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

it('describes storage truthfully: no cookies, and what local storage holds', function () {
    $cookies = LegalContent::toArray()['cookies'];
    $summary = implode(' ', $cookies['summary']);

    expect($summary)->toContain('sets no cookies')
        ->toContain('no analytics')
        ->toContain('strictly necessary')
        // Google is a third party and gets named rather than glossed over.
        ->toContain('Google');

    expect(array_column($cookies['items'], 'name'))->toBe(['odyssey.prefs', 'odyssey.legal', 'Session token']);

    foreach ($cookies['items'] as $item) {
        expect($item['kind'])->not->toBeEmpty()->and($item['purpose'])->not->toBeEmpty()->and($item['retention'])->not->toBeEmpty();
    }
});
