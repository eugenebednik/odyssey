<?php

namespace App\Contracts;

/**
 * Ends the link between somebody's account at Apple and Odyssey, once their account here is deleted.
 */
interface SignInRevoker
{
    /** Whether it can be done at all. Without that nobody has to be asked for anything. */
    public function isReady(): bool;

    /**
     * Never throws: the account is gone by then, and whoever deleted it is told how to end the link
     * themselves when this did not work.
     *
     * @param  string  $code  what Apple hands out when somebody confirms once more that it is them
     * @param  string  $identityToken  what came with it
     * @param  string  $subject  the account that was deleted
     */
    public function revoke(string $code, string $identityToken, string $subject): bool;
}
