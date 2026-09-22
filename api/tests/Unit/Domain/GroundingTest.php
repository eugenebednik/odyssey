<?php

use App\Domain\Curation;
use App\Domain\Grounding;

$reviews = [
    'The smoked meat sandwich is unreal. Get the cherry cola too.',
    'Best poutine in Montréal, and the crème brûlée was perfect.',
    'Loved the tacos al pastor and the fresh pastries.',
];

it('keeps items the reviews actually name', function (string $item) use ($reviews) {
    expect(Grounding::filter([$item], $reviews, false))->toBe([['name' => $item, 'source' => 'reviews']]);
})->with([
    'Smoked meat sandwich', 'Poutine', 'Cherry cola', 'Creme brulee', 'Crème brûlée',
    'Taco al pastor', 'Pastries', 'House special poutine', 'SMOKED MEAT',
]);

it('drops anything the reviews do not mention', function (string $item) use ($reviews) {
    expect(Grounding::filter([$item], $reviews, false))->toBe([]);
})->with(['Lobster roll', 'Wagyu tasting menu', 'Truffle fries', 'The food', 'and', '']);

it('requires the whole name, not one lucky word', function () use ($reviews) {
    // "meat" appears, "lovers pizza" does not
    expect(Grounding::filter(['Meat lovers pizza'], $reviews, false))->toBe([]);
});

it('allows labelled common knowledge only for famous venues', function () {
    $evidence = ['Huge museum, plan a full day.'];

    expect(Grounding::filter(['Mona Lisa', 'Winged Victory'], $evidence, true))->toBe([
        ['name' => 'Mona Lisa', 'source' => 'well_known'], ['name' => 'Winged Victory', 'source' => 'well_known'],
    ])->and(Grounding::filter(['Mona Lisa'], $evidence, false))->toBe([])
        // evidence still wins over fame when it exists
        ->and(Grounding::filter(['Mona Lisa'], ['Saw the Mona Lisa at last!'], true)[0]['source'])->toBe('reviews');
});

it('has nothing to show without evidence or fame', function () {
    expect(Grounding::filter(['Poutine'], [], false))->toBe([])->and(Grounding::filter([], ['x'], true))->toBe([]);
});

it('caps the model at three short, distinct suggestions', function () {
    expect(Curation::shortList(['Poutine', 'poutine', ' ', 42, str_repeat('x', 200), 'Bagels', 'Smoked meat']))
        ->toBe(['Poutine', str_repeat('x', 80), 'Bagels'])
        ->and(Curation::shortList('not a list'))->toBe([]);
});
