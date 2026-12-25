<?php

namespace App\Domain;

/**
 * A person as their identity provider describes them, once we have checked the signature.
 *
 * Deliberately small: a stable id to recognise them by, and the two cosmetic details a trip
 * needs. Whatever else the provider sends in the token is dropped here rather than stored.
 */
final class VerifiedIdentity
{
    public function __construct(
        public readonly string $provider,
        public readonly string $subject,
        public readonly ?string $email,
        public readonly ?string $name,
        /** Which of our apps the token was made for. */
        public readonly ?string $audience = null,
    ) {}

    /**
     * Apple sends a name only on the very first authorisation, and only to the client — never
     * in the token. So the client may pass one along, and it is used only when we have nothing.
     */
    public function withFallbackName(?string $name): self
    {
        if ($this->name !== null && trim($this->name) !== '') {
            return $this;
        }

        $trimmed = trim((string) $name);

        return new self($this->provider, $this->subject, $this->email, $trimmed === '' ? null : $trimmed, $this->audience);
    }

    /** What to show other people in a trip when nobody told us a name. */
    public function displayName(): string
    {
        $name = trim((string) $this->name);
        if ($name !== '') {
            return mb_substr($name, 0, 40);
        }

        $email = (string) $this->email;
        $local = trim(strstr($email, '@', true) ?: $email);

        return $local === '' ? 'Traveller' : mb_substr($local, 0, 40);
    }
}
