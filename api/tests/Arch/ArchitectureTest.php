<?php

arch()->preset()->php();
arch()->preset()->security();

arch('no debugging leftovers')
    ->expect(['dd', 'dump', 'ray', 'var_dump', 'print_r', 'env'])
    ->not->toBeUsedIn('App');

arch('contracts are interfaces')
    ->expect('App\Contracts')
    ->toBeInterfaces();

arch('the domain is framework-free and knows nothing about HTTP or vendors')
    ->expect('App\Domain')
    ->toUseNothing()
    ->ignoring(['App\Domain', 'InvalidArgumentException']);

arch('controllers stay thin: no direct vendor or provider access')
    ->expect('App\Http\Controllers')
    ->not->toUse(['App\Integrations', 'App\Contracts', 'Illuminate\Support\Facades\Http']);

arch('the app stores no user data: no database or models')
    ->expect('App')
    ->not->toUse(['Illuminate\Support\Facades\DB', 'Illuminate\Database\Eloquent\Model', 'Illuminate\Support\Facades\Session', 'Illuminate\Support\Facades\Cookie']);

arch('only integrations talk to the outside world')
    ->expect('Illuminate\Http\Client')
    ->toOnlyBeUsedIn(['App\Integrations', 'App\Providers']);
