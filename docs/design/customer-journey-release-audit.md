# Customer journey release acceptance (PR 316)

The standard is a fast, coherent Gokul ordering experience, not a copy of another app.
Keep the existing modern feature flags; preserve intentional branch-detail deep links and
legacy flag-OFF navigation. Delivery, pricing, inventory, payment and map confirmation
remain authoritative backend decisions.

| Surface | Acceptance checks | Evidence / regression |
| --- | --- | --- |
| Home, branch selection and ratings | One ordering home, aligned search and fulfilment, clear branch and mode, reviews stay in ordering context | customer-design, branch-discovery, branch-loading-reviews browser suites |
| Menu, search, categories, dish details | Compact loading, responsive cards, readable prices, repeated open/close, saved cart, availability and no legacy detour | loading-category-navigation, dish-details-reopen, menu-service-hours, customer-design |
| Delivery location and scheduling | Saved address, explicit pin confirmation, accuracy warning, actionable unavailable state, earliest feasible delivery; no technical setup steps shown | delivery location / checkout regression suites; real GPS and road coverage remain device/DEV checks |
| Cart, checkout and payment | One clear next action, alignment, totals and fee breakdown, no lost cart, guarded payment recovery | compact-mobile-checkout, payment-return-history, checkout-claim, stable-checkout-entry |
| Account, orders and support | Consistent navigation, readable status, account isolation, no legacy home detours, privacy/refund landmarks | customer-design, mobile-pages-account, customer-identity-recovery, customer-support-recovery |
| Notifications and permissions | Non-blocking popup, readable buttons, explicit opt-in, accessible dismiss | notification-opt-in, customer-alerts, customer-notification-inbox |
| Occasions, policies, about, careers | Same customer shell, responsive content, correct return destinations | customer-design |
| Responsiveness and accessibility | 320/390/640/1280 widths, flag-on/off, 44px key targets, focus-visible, reduced motion, contrast (4.5:1 normal text; 3:1 large text and essential UI boundaries) | customer-design, customerThemeContract, uxFoundation, loading-category-navigation |
| Perceived speed | No artificial menu delay, compact skeleton, no duplicate loading title, real progress, preserve cached content | loading-category-navigation; customer-design logs mocked navigation timings |
| Field performance | Measure p75 LCP ≤ 2.5s, INP ≤ 200ms, CLS ≤ .1 separately on mobile and desktop using existing sampled telemetry; inspect slow connections and cold startup | Requires actual field data; mocked navigation timing is only diagnostic |
| Native workforce OTP, notification sound | Verify provider configuration and successful phone login on registered staff/rider devices; foreground and closed-app notification delivery | Requires MSG91 and physical device acceptance |

Before merge: production build, full TypeScript/ESLint and Node suites, backend/CI
and all browser shards, then inspect screenshots and exercise the deployed customer
flow on iPhone Safari and Android Chrome. Screenshots and mock-based browser
regressions are useful but do not certify real GPS, SMS delivery, real payment or
rider dispatch. Do not publish customer data, place a real payment or dispatch
a rider during visual QA.
