<?php

use App\Domain\LegalContent;
use Illuminate\Support\Carbon;

it('serves the notice without a token', function () {
    $response = $this->getJson('/v1/legal')->assertOk()->assertJsonStructure([
        'app', 'tagline', 'authors', 'year', 'copyright',
        'about', 'privacy',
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

it('says plainly that nothing personal is kept', function () {
    $privacy = implode(' ', LegalContent::toArray()['privacy']);

    expect($privacy)->toContain('no accounts')->toContain('no personal data');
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
