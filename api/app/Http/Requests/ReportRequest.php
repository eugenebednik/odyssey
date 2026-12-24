<?php

namespace App\Http\Requests;

use App\Domain\ReportReason;
use Illuminate\Validation\Rule;

class ReportRequest extends ApiRequest
{
    /** @return array<string, list<mixed>> */
    public function rules(): array
    {
        return ['reason' => ['required', 'string', Rule::enum(ReportReason::class)]];
    }

    public function reason(): ReportReason
    {
        return ReportReason::from((string) $this->input('reason'));
    }
}
