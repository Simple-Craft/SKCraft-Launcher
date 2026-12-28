// Copyright (C) 2026 Torbikini <https://github.com/Torbikini>
// Please see LICENSE.txt for license information.
//
// Stands in for Bunny's SDK in the tests: it keeps the handler instead of serving it.
type Handler = (request: Request) => Promise<Response>;

export let handler: Handler;

export const net = { http: { serve: (given: Handler) => { handler = given; } } };
