## Premium customer discovery and contrast (January 2, 2027)

The owner-approved premium pass supersedes the earlier Home and phone navigation placement rules. The modern direct-ordering Home explicitly exposes both Delivery and Pickup once, with a shared branch/address context, a single integrated search control, the food feature before the category grid, real category imagery, and catalog-derived product prices (per item or per kg, never a quoted total). Branch ratings use a quiet inline star and review-count link with a 44px target; the existing accessible review sheet keeps real filtered comments. Menu reflects the selected ordering method and a compact alternate action. Cart and both checkout methods use a contextual summary with a single clearly labelled alternative-method action; pending payment still owns the only resume action. Order history, details and account never expose the browsing fulfilment selector. No changes to delivery preference persistence, map confirmation, coverage, stock, capacity, quote, authentication or payment rules.

The enabled phone browsing shell retains Home, Menu, Cart, Orders and Profile (including an empty Cart destination); the focused checkout and payment routes keep their existing exclusions. A small maroon active tint and darker navigation/secondary ink boost legibility. Home/menu search uses a unified warm-neutral reading surface with a 4.5:1 minimum contrast target for text and placeholders, readable rating labels, visible focus, and 44px targets. Keep truthful availability/disabled state, real published media, existing Hindi guidance, and all visual flag-OFF/Admin routes unchanged. Confirm mobile 320/390px and desktop without horizontal overflow.

## Direct customer ordering home

When Customer Home V2 is enabled and the pre-home intent gateway is off, Home opens the ordering storefront with branch selection and categories before campaigns. Selecting a branch on Home stays on Home. A menu deep link without a selected branch offers a picker in place, preserving the category in the URL. Branch directory ordering buttons open the selected branch's menu, and bottom navigation returns to Home. The branch detail routes remain available for directions, hours and existing links. The default turns the editorial gateway off. Set `GOKUL_FEATURES_PRE_HOME_INTENT_GATEWAY=true` to restore it for a controlled rollback. Branch changes still require the existing cross-branch cart confirmation.

The modern direct-ordering Home starts with the delivery address and menu search, then shows the selected branch's live categories and a compact food feature. Home search opens the existing menu search with the entered term. Pickup branch selection stays available on Home, and campaign and returning-customer actions retain their existing behavior.

## Menu search, availability and pairing guidance

The premium phone search field opens a lavender search panel near the top, sized to the visible viewport above the keyboard. Cancel restores the browsing position. Selecting a dish opens its category and focuses its card; selecting a recent query still searches by text. Keep dish names, portions, cart and pickup unchanged.

Show confirmed orderable dishes first within a category and move categories with no orderable dishes later. Exact search matches take precedence. The advisory menu preview retries transient transport failures once and briefly reuses an identical recent result; checkout still checks the current cart. Network failures never become sold-out or stock-readiness statuses.

Branch managers can save and publish dish pairings in Menu appearance. Prefer those choices when verified for the pickup, followed by relevant suggestions. Hide the rail when there is no match and keep the ordering guide behind a help icon next to pickup.

## Compact menu offers and pickup reminder

On the modern phone menu, the Offers shortcut sits beside Filters and previews a current saving when one is known. Its sheet shows the terms, eligibility and retry state. Spend-to-unlock progress stays in checkout; the menu cart dock shows the cart. Keep the shortcut dimensions stable when offers load or expire.

Keep the active order tab at the right edge. After the brief introduction, show a receipt icon and a count in a 44px control with a descriptive accessible name. The existing upcoming-orders sheet, dismissal and refresh behavior stay the same.

## November 3 colourful brand loading

The approved launch uses a deep burgundy gradient, ivory existing wordmark, muted gold food illustrations and a soft saffron glow. Pre-hydration boot shares its palette. Page loaders use cream/peach/saffron gradients with decorative inline SVG corner art; compact section loaders stay transparent. Existing logos, navigation, truthful stage-specific payment copy, eight-second delayed-response guidance and reduced-motion safeguards remain. No additional network assets, progress percentages, launch repeats, artificial waiting or changed checkout logic.

## Installed app launch recovery

An active service worker gives storefront document launches eight seconds to deliver the full server-rendered Opening Gokul screen, including its Retry link. The readiness marker follows the link so a partial screen does not end the deadline. Metadata, scripts, and hidden streamed sections do not end the deadline. Complete older documents without the new opening screen can still open during rollout if they contain content outside hidden sections. An incomplete opening screen is rejected even if the response ends cleanly. The worker only saves or reuses a full HTML document that reaches its closing tags and finishes; the opening marker alone is enough to stream the live response, but never to replace a saved page. The server-rendered opening screen offers a same-page Try again link after twelve seconds if hydration has not removed it, even when app scripts fail. On a timeout, connection failure, or server error, use an exact saved storefront page if available. If no saved page is usable, show the burgundy Gokul recovery screen with animated icons and make two bounded attempts to reopen the same page. Show the manual Try again link only after both attempts fail, or immediately if the browser cannot preserve the retry state. Normal documents retain their streaming response and redirects. Cache lookup is time-limited; a failed cache does not block recovery. After the opening screen, each nonempty chunk restarts an eight-second inactivity timer. If the live response ends incomplete or stops delivering data for that long, the worker tells only that page to use the same two attempts. The opening screen shows recovery progress while retrying and offers Try again after the attempts are spent. A hydrated page, a normal launch animation, and a page that finishes streaming do not trigger retries. Successful storefront hydration clears the spent retry count without changing navigation history. The recovery screen needs no external assets or app bundles, respects reduced motion, and works after the browser evicts cached pages. Keep the installed app identity, native launch artwork, cart, and checkout behavior unchanged.

## November 3 quiet order reminder

The owner-approved edge tab supersedes the floating bottom order tracker. Only Home (including branch Home) and Menu show it, independent of the branch being browsed. It introduces itself once per document visit, retracts after six seconds and can be swiped right to dismiss for the visit. The shared sheet provides keyboard-accessible dismissal. Cart, checkout, order pages, unrelated dialogs and focused text inputs show no tab. The reminder’s own modal keeps the tab inert behind its backdrop and preserves the current page scroll. No layout padding, navigation badge or cart-offer suppression is added. Keep existing cart and Categories placement. Group bounded cross-branch active orders by business date then time, with explicit branch names and pickup/delivery labels. Overflow links to paged active history; no extra polling or branch switching. Dismissal stops the reminder subscription; identity changes reset suppression. Existing owner-scoped order safeguards remain authoritative.

## November 2 meal checkout and order dock

Active order tracking is a compact floating surface, never a card above the home hero or menu. One owner-scoped, bounded 20-order summary query prioritises ready orders then earliest booked pickup/delivery. Overflow links to normal paged history; only the expanded order loads its branch contact. Existing polling, identity invalidation, backoff and offline safeguards remain. The dock clears the cart and Categories control, preserves safe-area spacing, and opens the shared accessible sheet for order/code/call/directions actions.

Meals render as one grouped cart item with immutable included portions; extra portions of identical products remain independently editable. Menu quantity controls show extra portions only. Stock reads carry product quantities/weights without recipe claims, avoiding partial-recipe pricing during menu batching. Quotes and order creation still revalidate full meal claims server-side. Ordinary resumes do not replay the launch animation. Meal additions retain scroll, drafts and the cart through stock-read failures.

Meal portions never fund an offer threshold or additional offer discount. In mixed meal carts, extra goods qualify before coin redemption; coins do not revoke that qualification. The offer amount is capped to funded extra goods after proportional coin allocation, so combined savings never overdraw food spend. Trusted server-authored component snapshots determine the remaining extra portion even for the same SKU; missing or invalid legacy snapshots fail closed. Earned coins remain available on discounted meals within existing redemption, exclusion and fee rules. Product/category offer exclusions and proportional coin allocation are preserved. No client-provided savings are accepted.

## October 28 customer discovery and food-first ordering

The customer-experience audit in [premium-customer-pass.md](premium-customer-pass.md)
supersedes earlier placement instructions: authored menu campaigns follow the first
four complete dish cards on phone and desktop. Keep size families together. Search
suggestions retain layout until an outside tap identifies its click target; keyboard
focus leaving the search still dismisses them. Explicit Saved navigation clears stale
browsing filters and never restores or replaces cart/pickup data.

Owner-authored branch/SKU food facts, chef picks and photo focus are optional; never
invent ingredient, allergen, popularity or serving claims. Published dish comments
use bounded cursor pages, actual dish-star filters and consent-safe customer names.
Favourites and recent queries stay bounded and device/branch scoped. Home reorder
continues through the existing guarded dialog. Keep launch motion and pinch-zoom
settings unchanged. Anonymous performance reports are sampled, bounded and explicitly
scoped to the current backend instance.

## Grouped menu ratings (October 27)

Grouped dishes display a rating-count-weighted score across their member sizes and the total number of item ratings. Photo selection, size ordering and current pickup availability never select or filter the score. Product summaries retain their average precision until display; unrated sizes add no votes. The existing bounded summary reads remain shared by phone and desktop.

## Clear branch and pickup recovery (October 27)

The modern phone menu keeps branch and pickup status ahead of search and category shortcuts. The compact category row reduces vertical space while keeping existing category navigation and measured header behavior. A checked empty normal-pickup window explains the next action and offers the selected branch telephone when configured; the pickup dialog offers the same help without changing the cart or saved pickup. A branch-detail read failure provides retry and all-branches navigation. Unknown or failed availability never becomes a promise of a pickup time, and priority-only availability remains distinct from normal pickup. Legacy presentation and backend ordering checks remain authoritative.

## Smoother ordering and visual refinement (October 23)

Pinch zoom remains intentionally disabled. The enabled customer shell uses warm neutral reading surfaces, existing maroon primary actions and emerald quantity/availability controls. Diwali campaign content, saved crops, carousel controls and reduced-motion behavior remain admin-owned. Phone campaign spacing, category imagery and support typography are more compact/readable; long campaign copy may grow naturally rather than being clipped. The floating Categories action stays above the measured cart dock in the left lane, clear of right-hand Add/quantity controls.

Verification attempts have a two-minute lifetime and bounded session/start/exchange reads. Only the current non-aborted attempt may accept SDK callbacks. A retry checks for an already-established session before requesting another OTP. Optional install/notification invitations yield to native/custom modal tasks, active verification and ordering guidance. Social follow links are an inline thank-you only after server-confirmed paid order details, never a timed overlay during browsing.

Branch-specific menu browsing preferences (search, category/family, price/size filters and scroll) are session-only with a thirty-minute expiry. They do not restore or mutate cart, pickup, identity or reservations. An explicit category URL takes precedence. A same-branch catalog-refresh failure retains the last loaded dishes and shows a retry notice; purchase and checkout checks remain authoritative. Initial loading uses stable product skeletons rather than replacing already-loaded menu content.

Checkout policies remain fully available behind a disclosure. Desktop pickup/details/review share a contextual cart/branch/pickup side summary; no browsing-cart summary is shown for a pending order or on reserved payment stages. Existing route sequencing and authoritative acceptance checks remain. Offline recovery explains the saved-cart state, retries the original document when connectivity returns and offers branch help.

## Customer ease and recovery (October 23)

The shared payment Back dispatcher is installed synchronously through Next client instrumentation before router hydration; Window listener registration order matters even for capture listeners. The active payment guard is registered before the pending-payment UI can paint, including legacy Back. Cancellation remains an explicit navigation-triggered, server-checked action; unresolved cancellation keeps the customer on the payment page. Browser failures retain recovery traces.

The consolidated phone checkout names its next action: phone verification, branch confirmation, pickup selection/confirmation, checking the total, then payment. The branch acknowledgement appears before items. Clear cart requires confirmation; item removals (including the minus button at the final unit or minimum weight) offer an eight-second Undo, including the last item. Undo and weight edits reject changed cart, branch, pickup or reservation/checkout state. Editing a weight reuses the quantity sheet with an Update quantity action. Availability and accepted-price checks remain authoritative.

Fresh checkout documents without usable settings show a branded retry/menu/orders recovery surface. Error and missing-page fallbacks keep saved state. Menu search recognizes a small set of common spellings and Hindi food terms locally and matches category words. Active category, price and size filters can be removed individually. Unavailable items can open the existing pickup chooser directly; the prospective item is checked alongside actual cart amounts. No item is added or pickup saved by opening the chooser.

Enabled modern home, branch-home and menu pages show the newest active verified order. One shared memory-only summary request runs every 15 seconds while visible and online, or every 60 seconds when no active order exists. Transient failures back off from 30 seconds to two minutes and respect longer server Retry-After delays, including across visibility changes and route remounts. Identity invalidation and final unmount clear the summary and abort requests; stale responses cannot repopulate it. Branch contact uses the order's branch, independently of the browsing branch. Pickup-code links open the existing authenticated code surface; codes are never fetched into the shortcut. Hindi system guidance retains the shop's product/category names and stable API values, including cancellation reasons.

## Admin-managed menu promotions (October 17)

The phone promotion below Offers & savings uses published Menu appearance banners across Food, Sweets, Bakery and Snacks. Remove built-in seasonal/snack copy and artwork from that position. One branch-scoped, uncached appearance read serves the phone strip, desktop banners and category order. Preserve admin translations, saved framing, category destinations and server-filtered visibility/schedules. Empty or failed optional campaign reads show no promotion and do not block ordering. Homepage campaigns remain separate.

## October 8 simpler menu and cart pickup

The customer menu keeps one category list, with all portion sizes together. Phone menu families use one product row per item, including retail sweets and snacks. Photos stay clear; disabled Add controls and one inline reason explain unavailable items. Identical reasons for grouped sizes share one message; do not split categories into available and other sections. Pickup changes with a cart show only times approved for all cart quantities and product booking horizons, then recheck that date before confirmation. If the saved date has no matching times, open the first matching date as a draft. Cancellation, failures and stale responses preserve the cart and saved pickup.

## October 7 customer polish follow-up

Published landing videos use a neutral charcoal scrim, white text and maroon primary actions. The enabled customer footer is compact charcoal with readable links and a compact FSSAI line. Shared loading states use an indeterminate progress strip, stage-specific payment copy and an honest delayed-response message after eight seconds; reduced motion keeps a static strip. Loading presentation never implies paid status or changes gateway/retry logic.

Landing Plan an occasion always opens `/occasions/branches` before the customer explicitly chooses a branch. The chooser preserves the existing cart-safe branch switch, blocks non-operational branch actions and has bounded loading with retry. The occasion header uses the shared back control. Floating menu categories use a dark panel above the measured cart dock, real item counts, bounded internal scrolling, background scroll lock, Escape/outside dismissal and restored focus.

## Consistent loading and floating categories (October 7)

Customer launch, route streaming and page/section data loading share the maroon flower wordmark, white/peach surface, muted readable message and restrained animation. These boot surfaces render before backend flags arrive; they use the shared brand independently of those flags. Staff sessions, identity/payment safeguards, bounded reads and retry behaviour stay unchanged. Route changes never replay the launch; payment-app returns keep their existing bypass. Reduced motion removes launch, spinner and navigation motion. Existing navigation progress feedback remains delayed to avoid flashing on fast routes; no artificial transition delay or whole-page content animation is added.

The enabled contextual menu has a floating Categories action above the actual measured cart/offer dock. Its sheet lists real branch categories; choosing one clears conflicting search/price/portion/family filters, commits the exact category, opens the section and then scrolls to it. All items restores the catalogue. Category selection never mutates the cart or navigates to another branch. Offer names and the offer strip use the same outline label/tag icon. Keep fixed controls separated, allow the last product to scroll above them, and preserve existing ordering and the flag-OFF layout. Desktop also exposes exact category jumps.

## Shared customer design and branch overview (October 7)

Checkout header branch-change controls retain white text on the maroon surface; generic primary-link colour overrides must not reduce their contrast.

The owner requested that the merged premium menu palette and presentation apply across the customer app. This direction supersedes the earlier page-specific palettes below. `customer-design.css`, loaded last by AppShell, defines maroon branding (`#980c31`), maroon primary/payment actions (`#8f1838`), emerald quantity/availability controls (`#087f55`), charcoal ink, white cards, lavender support panels, peach editorial heroes and mint pickup/rewards surfaces. Status colours remain meaningful. The effective `futuristicStorefrontV2` or `checkoutExperienceV2` flags enable `data-customer-design="reference"`; staff/admin and flag-OFF surfaces retain their presentation.

Customer phone pages share the menu wordmark, compact single-row header and four-destination Home/Menu/Orders/Profile navigation. Checkout keeps its existing focused navigation and cart edits; the cart remains reachable through the menu cart action and desktop navigation. The welcome experience retains published campaign media with the shared palette. Module styles for arrival, home, brand and public careers are also scoped to this shared shell.

Branch home introduces the branch separately from the ordering menu: a configured cover image (branded fallback if missing or failed), branch name and description, explicit online-pickup status, one primary Browse menu action, address, configured hours in IST, directions/telephone, a short pickup guide, published offerings and customer reviews. It does not render Add controls or imply live opening status from incomplete data. Existing cart-safe branch switching remains required before ordering at another branch. An unavailable operational branch is still blocked by the shared guard. Details and bulk-order routes remain accessible. The legacy branch page is retained with visual flags OFF.

Review the shared shell on 320/390/640px and desktop, long branch names, missing photos/data, enabled/disabled pickup, operational closure and flag-OFF paths. `customer-design.browser.mjs` covers the route-wide presentation; existing checkout, account and menu tests remain required. The prior menu reference's exact visual acceptance remains OPEN; this extension does not imply that the owner approved pixel-exact matching.

## October reference-inspired customer presentation

The owner’s latest direction supersedes the earlier cream/teal/coral presentation in the enabled customer shell. Use white surfaces, charcoal ink, emerald controls, pale neutral section backgrounds and blue savings accents. Real food photography takes priority over explanatory panels. Shared shell ownership, effective flags, authoritative prices, pickup checks, identity and payment recovery remain unchanged. The flag-OFF and staff presentations retain their existing styling.

`reference-storefront.css`, followed by `customer-polish.css` in AppShell, owns this coordinated rebrand. Phone menu rows use larger photos and white/green Add controls; pickup date/time selections explicitly pair green backgrounds with white primary and secondary labels. Pairings appear as a contained inline carousel only after verified suggestions are available. Without a chosen pickup date, suggestions are checked against the server’s current IST date; this does not select or promise a pickup slot. Adding still rechecks availability. Pairings use a compact, stable 272px region with readable loading/empty states so delayed availability, history and offer reads never move following products. Details remain available through the menu tabs, including across viewport changes. Savings use blue; pending/loading states never imply a completed payment. The follow-up `customer-polish.css` aligns notification timelines, white order cards, blue pickup-code panels and compact checkout sections. Pay uses reddish maroon `#8f1838`; menu quantity controls remain emerald. The fixed cart always provides a savings/discovery row when add-ons are enabled, using only verified server targets or an explicit pickup prompt. Pairing skeletons render immediately; verified branch results do not wait for historical favourites. Feedback never hides fresh inline cards. Standalone phone edge swipes activate the existing Back link only from the leftmost 24px after a deliberate horizontal drag; native browser gestures remain browser-owned, and open dialogs/payment-recovery routes retain their guards. Count/entrance motion respects reduced motion.

# Customer theme contract

## SCRUM-107 owner-approved arrival palette

The arrival screen and approved eight-item menu demo define the shared customer appearance when the effective customer visual flag is on: deep teal `#092725`, hero teal `#143936`, cream `#fffaf2`, coral action `#c76752`, readable ink `#172e2c`, and light bordered surfaces. `frontend/components/layout/customer-journey.css` applies these tokens within `.future-storefront` across menu, cart, checkout, orders, navigation and overlays. The server's effective flags still control the visual shell; the flag-OFF appearance is unchanged. Branch cards open the selected live menu. A cross-branch switch explicitly reviews the current cart and, only after confirmation, clears it, resets the selected pickup slot and opens the new branch menu. Placed orders are unaffected. A real paid `CONFIRMED` order alone receives the prominent confirmation tick.

Across customer pages, decorative text and action labels resist accidental selection; inputs, prices and order numbers remain copyable. The viewport fits narrow screens without page-wide horizontal movement, while intended carousels retain contained scrolling. Buttons use touch manipulation to avoid accidental double-tap zoom. The owner's subsequent request on 27 Sep explicitly opts for a fixed device-width mobile viewport without pinch zoom; the viewport declares `maximumScale: 1` and `userScalable: false`, and the customer shell allows panning while disallowing pointer pinch gestures. Browser or operating-system accessibility settings may override those controls. Layouts must still reflow with larger system text and desktop browser zoom.

The approved Sprint 2 customer visual direction lives in the shared customer shell. New customer stories inherit it automatically when they render inside `AppShell`; staff and admin screens keep their own design.

## Implementation rules

- Keep customer pages inside `frontend/components/layout/AppShell.tsx`. The shell owns the header, branch control, footer, mobile drawer and bottom navigation. Do not add a second customer header or mobile navigation in a page.
- Add visual rules to `frontend/components/layout/futuristic-storefront.css` under `.future-storefront`, or to a feature stylesheet scoped beneath that class. Reuse the existing ink, muted, gold and border variables and the shared focus and reduced-motion treatments. Keep flag-OFF presentation intact.
- Checkout's frame and navigation are in `frontend/components/checkout/checkout-experience.css`; keep it visually aligned with the shell. Preserve checkout's functional branch change and progress flow.
- `futuristicStorefrontV2` is the independent customer-wide visual switch; the effective `checkoutExperienceV2` also turns on the shared shell so checkout never mixes old navigation with the new frame. The backend publishes effective values via `/api/storefront/features`. Do not use a client-only flag or hardcode an always-on theme.
- Check desktop and narrow mobile for home, menu, product, cart, checkout, orders, profile and the drawer. Check keyboard focus, reduced motion, long branch names, and a cart with items before approving a new customer story.
- A deliberate rebrand should change this contract and shared components in one reviewed PR. Do not restyle a single story into a separate visual system.

The `frontend/tests/customerThemeContract.test.cjs` regression runs in GitHub Actions. It checks that the shell still owns both navigations, loads the scoped stylesheet, and uses the server's effective feature flags. Visual review is still necessary for new pages; a static check cannot prove every layout is consistent.

## Approved branch menu and pickup presentation

When the backend enables the customer visual flag and `contextualStorefrontV2`, `/menu` uses the editorial branch layout. Its gallery shows only real live-menu product photos, labelled by product name; it never pretends to show a branch interior. A branded fallback replaces missing imagery. Prices, units, availability, cart actions and branch switching retain their existing authoritative sources. The standard menu remains the flag-OFF path.

When effective `checkoutExperienceV2` enables the enhanced pickup step, the same editorial shell presents available slot choices as buttons instead of a long dropdown. The existing cart-wide availability response determines enabled times, priority charges and conflict recovery; the standard selector remains the OFF path. The global loading surface shares the approved teal palette and respects reduced-motion settings. Future restaurant-table, bulk occasion and banquet booking work follows `branch-booking-visual-contract.md` after that contract is merged.

## Hindi and compact mobile checkout

The shared customer and staff headers expose a labelled English/Hindi control at all times; language preference is independent of checkout rollout flags. Hindi uses native Devanagari font families, normal letter spacing and generous line height while retaining the approved colours. On phones, review and offers use one primary action in the page flow, beside the total. Avoid floating price tiles and repeated price confirmations. Language uses a compact header trigger with a popover, without adding a header row. Optional add-ons form one horizontal scrolling row with contained overflow and visible actions. The arrival header keeps the clickable brand at left and language at the far right. The language popover renders above clipped header containers so both choices remain visible on phones.

## Compact phone ordering

Below 641px, the enabled customer shell uses compact menu rows with product photography and 44px controls at right, shorter branch/checkout sections, horizontal add-on cards and a slim bottom action with its own content spacer. Desktop typography, gallery, grid, checkout and navigation stay unchanged. With `simplifiedCheckout`, `checkoutExperienceV2` and `acceptedCheckoutQuote` effective together, the phone menu Continue action opens `/checkout/mobile`. Cart edits, pickup selection, inline verified contact, the best eligible offer, price details and add-ons stay on one page, and Pay opens the configured gateway. With only simplified checkout effective, the direct pickup selector remains the fallback; desktop retains `/cart` and its existing steps. Enabled compact phone visits to `/cart` redirect to `/checkout/mobile`; desktop and flag-OFF cart presentation stays unchanged. Payment preparation and hosted redirect display a branded loading screen without flashing the reserved-order recovery card. The phone checkout provides Branch home, Back to menu, per-item removal, selected-item bulk removal and Clear cart; removing the final item returns to the menu automatically. Pickup changes use a compact, centred native dialog with the desktop date/time card styling, visible Close, outside-tap/Escape dismissal and explicit confirmation; cancelling preserves the previous pickup. Confirmation rechecks the selected date with the current cart on the server; unavailable slots or a failed check preserve the saved choice and leave the error in the dialog. Phone cart settings outages, including fresh offline visits without cached flags, offer an explicit recovery surface and retry without hiding the saved cart indefinitely. First-time phone verification still requires the provider’s OTP interaction. New pickup and delivery orders require verified owner sign-in by default (`GOKUL_CHECKOUT_GUEST_ENABLED=false`); browsing stays open. Identity outages preserve the cart and block unverified checkout rather than silently allowing guests.

A branded phone welcome lasts at most 2.4 seconds on document entry, with automatic G → brand → tagline animation and Escape dismissal, and does not restart for client navigation. A long app resume shows it again except during checkout or order detail/payment return. Direct payment returns and order details skip the welcome. It never waits for the API. The selected branch menu is prefetched once and consumed within 15 seconds; unused entries expire automatically; consumed in-flight requests retain their original 15-second deadline and deduplicate warmups until settlement; the cache and active warmups together hold at most three branches, and expired/evicted requests are aborted; the first eight product images and stored branch cover are warmed without blocking entry. Mobile paid returns show a branded verification loader until order navigation; Pending verification offers compact check/resume/cancel controls and keeps temporary failure, cooldown and paused-polling notices visible; deliberate navigation preserves the same stay, keep-order or provider-verified cancellation choices as desktop; failed/expired payments show compact recovery rather than the full desktop payment page. Compact mobile order history and detail reuse authoritative status, readiness notices, branch contact, pickup codes and reviews. Paid orders download a paginated PDF invoice from recorded item, tax, fee (including delivery), offer-savings and total amounts; unpaid orders never receive a paid invoice. Invoice PDFs embed English, Hindi and Tamil fonts, render selectable/searchable text, and expose document language, title, headings and paragraphs in logical reading order. Shaped Unicode text retains its original copying order. The PDF module and font files load only on download; a font failure shows a retryable error. Desktop order and payment layouts stay unchanged. Order detail retry opens that order’s payment recovery. Recovery reads its fulfillment type from the server and checks the provider before releasing reservations or starting a fresh checkout; a provider error preserves the existing order, and late capture follows refund reconciliation. Payment methods and native app handoff remain controlled by the configured provider.

Mobile portion choices are explicitly linked in Admin → Menu → Mobile portion choices. Group cards and quick-browse shortcuts retain the original SKU IDs, branch prices and stock; Half/Full prices are never inferred. Mobile category, maximum-price and portion-choice filters combine, without a diet filter. Desktop continues to show its original separate products. Customer-specific draft offers require a live phone-matched session, final total changes block gateway opening, and an interrupted order POST is recovered using its exact persisted request and idempotency key. Existing reservations are resumed rather than silently duplicated.


## Compact phone branch, celebrations and account

Below 641px, the effective customer visual shell also compacts branch home/discovery and celebration planning: shorter heroes, small rated-item photography, contained branch/category navigation, and smaller catalogue cards retain the existing branch data, quantity/unit controls, packing, IST dates and reviewed-quote submission. The mobile label is “Celebrations & Gifts”; desktop labels and campaign headlines stay unchanged. These rules are scoped to `.future-storefront` inside the phone media query; the desktop and flag-OFF presentation remain intact.

The phone header has one account control (initials when signed in, Log in when signed out), language and notifications, with a compact branch row below. Its account control and bottom Profile both open `/profile`, the shared mobile account/menu screen. A visible Back to menu control always offers a reliable exit. Public browsing, celebrations, about, privacy and social links remain available to guests; authenticated account sections retain badges, history, favourites, addresses, preferences, details and notifications. The mobile account screen exposes Log out without requiring the details tab; failed logout keeps the signed-in state and explains the failure. Staff dashboard access remains checked against the existing staff session. Desktop keeps its existing hamburger and profile presentation.

An empty consolidated mobile checkout shows a clear explanation, a full-size Browse menu button, Back to menu and selected Branch home links. Saved-cart, final-item removal, pickup confirmation, verified identity, reservations, accepted quotes and payment recovery remain unchanged.

## Phone bulk orders and profile refinement

Below 641px in the enabled shell, the branch home uses contained four-column navigation and a bottom Browse menu action. The mobile occasion entry is Bulk order; its requests remain inside that flow and appear as a separate authenticated link in Profile → Order history. Desktop labels, tabs and actions are retained. Mobile profile public links omit duplicate Menu, Cart and Bulk order entries; compact badges and a clearly unavailable rewards panel prepare the layout for future points without inventing a balance. Branch and bulk inputs must fit inside the phone viewport, including larger text and real photos. Checkout item rows show current menu line amounts for both pieces and selected weights; authoritative quotes, fees, discounts and payable totals remain unchanged.

## Customer order numbers

A confirmed retail order receives a permanent short numeric label, shown as Order #1, #2 and so on across customer history/details/profile, invoices, staff queues/details/handover and kitchen tickets. The database sequence is shared across branches and never resets by date; rolled-back transactions can leave gaps. Existing confirmed/fulfilled orders are numbered during migration. Pending/failed orders retain their reference until confirmation. The original opaque reference continues to identify API routes, payment recovery, owner checks, mutations and saved histories. The public label is never an access credential. Staff may look up the short number across pages with ORDER_VIEW and existing branch authorization; pickup still requires the four-digit pickup code. Layouts and checkout/payment flows stay unchanged.

## Customer logout and notifications

Customer logout requires an explicit confirmation, with Stay signed in focused by default. Escape and outside dismissal retain the session; a failed logout retains sign-in and permits retry. Notifications use the dedicated /notifications route from both the header bell and profile, retain a safe same-origin return path including query/section, and default back to Profile for direct visits. The former profile notification hash redirects to this route. Private notifications remain gated by the effective inbox flag and verified identity. Phone cards use compact spacing, readable IST timestamps and short actions without exposing internal references in action labels; desktop card spacing and working read/preferences/review actions remain.

## Compact mobile installation

Below 641px, the effective customer visual shell offers an optional compact Home/branch-home/Profile installation card with the same teal, cream and coral palette and tactile 44px controls. Chromium uses one centrally owned browser install event; iPhone uses an explicit, accessible instructional bottom sheet. Actual standalone launches hide promotion; local preferences only enforce cooldowns. Active verification and checkout/payment/order routes suppress the new promotion. The canonical manifest, root worker scope, existing automatic update flow, desktop and flag-OFF legacy presentation are preserved.

## Branch operations and timed menu availability

Service rules reuse the current menu cards and controls on mobile and desktop. Unavailable items show their server-derived IST reason; addition and increase stay disabled until availability is rechecked. Service enforcement defaults OFF and preserves original filtering. Branch closure uses the existing teal/cream shell and a clear branch-selection action, while order history and payment recovery remain reachable. No new checkout or desktop navigation layout is introduced.

## Focused mobile accounts and branch safety

Below 641px in the effective customer visual shell, Profile is a compact overview with earned visit recognition, the real rewards wallet and a single navigation list. Badges, history, addresses, preferences and details have focused `/profile/[section]` pages; Rewards has `/profile/rewards`. Focused pages return to Profile. Notifications retain the exact safe origin path, including query parameters, and display compact readable IST cards. Desktop and flag-OFF navigation and presentation remain in their existing paths.

Recognition ticks are grey after one, blue after five and gold after twenty completed paid, owner-bound orders. They indicate earned Gokul recognition, not identity verification. Refunded orders do not count. Admin → Earned-visit offers configures an audited minimum for each existing offer; zero preserves its existing eligibility. Existing minimum spend, exclusions, validity, scope and usage caps still apply. Customers can choose another eligible offer; the automatic selection continues to maximize their eligible saving.

Mobile checkout shows the selected pickup branch and address and requires explicit confirmation before a new payment. Changing branch details resets that confirmation; an interrupted order request still recovers its original saved branch/request/key. Cancellation terms are linked before payment. The server allows customer cancellation of future-slot confirmed paid orders only before preparation eligibility, using the same normal, priority, delivery and early-packing policies as the kitchen. Current-slot and already-preparing orders cannot be cancelled by the customer. Manager overrides retain existing permissions. Order details show the provider refund ID and merchant refund request reference when available; neither implies an ARN/UTR or bank credit. The confirmation reviews the food refund and retained priority/delivery/convenience/payment fees, including fee taxes. Food refund requests retain the original captured payment amount and record their separate refund amount. No screen claims bank credit before provider confirmation. Repeated or concurrent requests recover the same correction and refund reference.

Admin/manager order correction uses existing order/refund permissions and branch authorization. A confirmed pickup order can move before preparation only when item prices, taxes and branch charges match. Receiving inventory and pickup capacity, source release, branch/slot update and audit commit together; failure rolls everything back. Public order number and pickup code remain unchanged. Customers and the receiving staff inbox receive the updated pickup branch; old branch alerts are no longer actionable.

Name suggestions remain optional and never add an OTP or login requirement. On the focused mobile address page, an explicit location action makes one browser geolocation request and a server reverse lookup, then fills an editable draft. It never saves automatically or tracks location. Without configured geocoding, customers enter addresses manually.

## Mobile ordering guidance and suggestions

Below 641px in the effective visual shell, branch selection uses a contained photo, readable address and collection action. The menu provides a direct pickup-time sheet when smart availability is enabled. Expired IST selections are hidden from the menu; a replacement needs future capacity, at least one available menu product and a fresh server confirmation. With items in the cart, the same response checks their actual quantities and weights; conflicts stay inline in the sheet and preserve the saved selection and cart. Cart, branch or pickup changes during confirmation invalidate the response.

With pickup add-ons enabled, mobile menu pairings use branch basket suggestions and up to three owner-bound completed paid visits. Suggested additions are checked against the selected slot and checked again before addition. Historical candidates without a slot check receive one batched dated inventory check independently of the smart-availability flag; failed optional checks hide unverified candidates. Published ratings identify customer-rated favourites. Offer progress uses server preview spend targets, excludes fees and never promises unverified savings. Selected weighted portions show their current menu amount. Slow/save-data phone connections skip optional launch warmups, eager menu image downloads and autoplay campaign video; browsers without connection information retain existing media behaviour.

Compact checkout keeps coins collapsed, offers and bill details in dismissible bottom sheets, and compact optional additions. Tapping Pay now while identity or branch consent is missing guides and focuses that requirement without making a payment. The original server quote and idempotent order validation remain authoritative. Gateway-marked reserved orders returned to compact checkout resume payment status recovery.

In compact pending payment, deliberate same-origin links and in-app browser Back check the provider and cancel an unpaid reservation before moving to the requested page. The order lookup and cancellation share a 15-second deadline. Failed verification offers Stay or Retry; a timed-out cancellation has an uncertain server outcome and must be checked again, never reported as unchanged or successful. Confirmed payments preserve the order. Closing a browser or leaving the site cannot guarantee an asynchronous cancellation and retains existing server reservation expiry/recovery. Desktop and flag-OFF pending navigation retain the original Stay, Leave and Cancel choices.

Payment lookup and status refresh also have 15-second deadlines. A waiting mobile leave dialog can be dismissed while a status refresh runs; once cancellation starts it remains protected until the bounded outcome is known. Checkout additions abort on context changes/unmount, have a 15-second validation deadline and cannot mutate the cart after abandonment. Failed favourites availability exposes a visible retry. Identity changes immediately invalidate historical favourites, offer results and pending personalized additions. Mobile suggestion and floating offer regions reserve their footprints so delayed results do not move the following menu product or Continue action.

The add-on quote-refresh phase also has a 15-second deadline shared across reservation lookup, quote, update and offer reads. Quote-read failure restores an unchanged cart; an uncertain reservation mutation retains the addition and requires a server recheck before payment. Visible suggestion order is stable when offers/history arrive. Identity changes publish an anonymous cross-tab invalidation token; visible-page resume revalidates personalization even if storage is unavailable. Mobile pairings use a compact summary and an explicit dismissible bottom sheet with stable dimensions with photo-led cards, rather than a nested vertical menu scroll area. Empty/loading summaries remain compact; longer sheet content scrolls normally and dismissal restores focus.

Phone menus prioritize search, filters and pickup time above products, omit the duplicated branch ribbon and introductory highlights, and show customer-rated favourites inline after the menu. Public branch offer terms are available before adding items or signing in; personalized, visit-restricted, inactive and globally exhausted promotions are excluded from that catalogue. The menu keeps a fixed compact offer-strip footprint. Cart-specific offer eligibility and remaining spend load independently of the pairing rail, and public terms never claim an actual applied discount. Continue opens checkout directly. Pickup, identity, optional additions and quote reads continue inline; savings appear only after the current checkout preview verifies them. There is no checking-savings modal; the Woohoo confetti popup opens only after a positive saving is verified for the unchanged arrival context.

Public menu promotions reload on visible-page resume and at most every minute while visible. Catalogue refresh invalidates prior cart offer previews; pending or failed catalogue reads hide old public claims and expose guest-accessible retry. Offer expiry is published as a UTC instant derived from IST business time and removes expired entries without waiting for a menu revisit. Hidden pages do not start periodic catalogue reads.

Menu branch pairings use a single bounded batch of at most eight candidates. Selected-slot recommendations include server verification of capacity, preparation, dated stock and existing-cart conflicts; the client skips the duplicate slot read only when that response explicitly confirms verification. Older responses retain client verification. Without a slot, discovery checks the requested date once without searching later dates. Customer history loads independently and never restarts the branch recommendation read; addition still rechecks availability and current cart/pickup context.

## October reference ordering refinement

The latest reference uses white cards on pale grey, black capsule category tabs, emerald additions and maroon `#8f1838` phone verification/payment actions and orange `#ff5200` review actions. Checkout renders the phone section first and checks public identity configuration and the private session concurrently; OTP still belongs to the configured provider. Complete your meal mounts without waiting for pickup availability, with additions disabled until the chosen pickup is checked. Its Popular/Beverages/Sides tabs switch locally over one bounded eight-candidate response; exact beverage/drinks/juice and side/snack/starter category names determine the latter groups. Other categories remain Popular; empty groups explain when no additions fit. Categories with different names need catalogue naming alignment. The bottom Items control opens branch categories and counts locally. Phone Recommended picks use a two-column photo grid over the current available catalogue, refined by real ratings when they arrive. Regular catalogue categories and genuine configured combos use full-width detail-left/photo-right rows with visible descriptions. Each section is expanded on first load and refresh; a native disclosure collapses it for the current page only. No synthetic personalized combos or ratings are introduced. Completed-order cards link to real order/item reviews; delivery ratings are not invented. Invoices retain recorded totals, multilingual selectable text, pagination and native PDF download with a clearer green brand rule, section bands and paid-total highlight. Desktop and flag-OFF presentation stay intact.

Review refinements: pairing grid cells exist only with actual pairing content. Compact meal cards retain visible portion/weight and tax labels. Failed discovery has its own non-blocking explanation and Retry additions action; only a successful empty result claims no additions fit. Retrying hides previous response cards until the new response settles.

Compact menu cards keep service-availability status messages visible, including opening times and pending availability rechecks. The category badge is hidden; descriptions, selected portions and service status stay readable in the full-width rows.

## Stable mobile checkout entry

Mobile checkout stays on one page during identity, pickup and price discovery. The phone section reserves its footprint while checking and does not offer an OTP action before the session is known; the bottom action remains disabled during this initial check. Verified savings appear in the Offers & total summary. Menu arrivals retain the bounded Woohoo confetti popup after positive savings are verified; no loading/checking modal blocks discovery. Checkout verification and payment buttons use maroon `#8f1838`; the review action retains its own styling. Actual payment handoff keeps its secure-payment progress view.

Mobile checkout uses the bottom ribbon as its single phone verification action. It starts SMS verification directly; the inline identity section displays status and errors without a duplicate Verify with SMS button. The ribbon is disabled while verification is in progress.

## Colourful mobile customer shell

Below 641px, the enabled shared shell uses a maroon brand with a pale rose header, emerald Home, orange Menu, maroon Cart, blue Orders and violet Profile icon tiles. Header language, bell and account controls use blue, amber and violet tints, with SVG purpose icons and labelled controls. Pickup uses a blue map pin. The footer uses deep maroon with cream text. Order cards and detail status panels use amber/blue/emerald/red/slate tints derived from real status, retaining explicit labels. Mobile order history refreshes on visible-page resume or network restoration; error retry remains. Active order detail retains its existing 15-second updates, with no redundant manual Refresh status action. Desktop and flag-OFF layouts retain their controls and palette.

The shared footer includes Admin sign in at `/admin`, relative to the current deployment host, with prefetch disabled. It retains the existing admin authentication and permission checks. Menu uses a plate with cutlery and Cart a takeaway food bag; labels, routes and cart count remain unchanged.

Mobile navigation keeps a white shared surface, restrained pastel icon tiles and dark inactive labels. The current route alone receives a solid purpose-colour tile with a white icon, a subtle tinted background, a top selection bar and a bold label. Selection therefore remains identifiable without colour alone. Labels wrap instead of truncating at narrow widths or in Hindi. Text contrast is checked at 4.5:1 and icon contrast at 3:1 on rendered backgrounds; 44px targets and reduced-motion treatment remain.


## Focused customer notification inbox

The enabled customer shell uses maroon All updates/Unread filters, visible search and separate Unread/Read sections. Each order or bulk request has one latest-event card, with its earlier loaded events collapsed behind a labelled disclosure. A blue dot and explicit section identify unread groups; pastel green progress, amber exception and blue general-update icons supplement the real event title. Complete messages, IST dates, exact order links, optional reviews, read acknowledgements, pagination, verified-account isolation and notification consent remain available. Refresh and retention help sit inside More options; settings stay collapsed. Colours are scoped to the effective customer shell.


Mobile order history checks active orders in the selected branch every 15 seconds while visible and online. Refreshes never overlap; the last successful cards, search, filter and page stay in place during background reads and temporary failures. An error explains failed updates and retains retry. Periodic reads stop once the selected branch has no active orders; visible resume and reconnection still refresh immediately. Identity/history changes invalidate the retained view. Desktop and flag-OFF retain their existing manual refresh.


Navigation feedback uses one fixed 3px maroon progress line after a 350ms delay, with a screen-reader status and static reduced-motion treatment. Link labels and dimensions never change. Tapping the current primary navigation URL or repeating its in-flight destination is ignored; modified/new-tab navigation remains native. Individual Link completion tokens prevent an older completion from hiding a newer transition. Route completion and a 15-second safety timeout clear pending feedback and tap deduplication.


Phone checkout separates each cart item into its own white bordered card. Remove uses rose/red, Clear cart uses a restrained maroon tint and Select items remains blue; all retain 44px targets. Offers & total uses a pale blue panel and a percent mark, while Complete your meal uses a quiet warm tint immediately below cart items. Add-on exclusion, pickup checks, verified quotes, pending-order/attempt suppression and payment locking remain unchanged. Styling is scoped to the enabled phone shell.


Phone menu ratings use pale green badges only for real published ratings; unrated/loading labels stay neutral. The maroon floating Items action uses the shared plate-and-cutlery icon. It opens a compact dark native modal category panel above the bottom controls, with plain light category names/counts, keyboard/outside dismissal and focus restoration. The floating Items panel is the only phone category navigator; the duplicate filter/category row below Search is removed. Recommended and All items provide local section jumps. Category jumps clear an active search to reveal their destination. Repeated unfiltered category jumps preserve product-array identity and do not restart pickup reads. Menu discovery sheets fix the background body at its saved scroll position, contain their own scrolling and restore the prior page position and styles on dismissal/unmount. Category selection then navigates to and expands the chosen section without filtering away other categories.


Order-detail reads share one in-flight request, have a 15-second deadline and abort on order changes or page departure, including a pending handover response. Hidden/offline pages skip periodic reads. Failed background reads retain the last successful order with an explicit retry notice; a successful read clears that notice. Completion stops active polling and removes the pickup code.


Verified phone cards fit their content; the loading verification panel retains its reserved height until identity resolves. Order details clear on account changes and 401/403/404 or other permanent read failures, while transient network, timeout, rate-limit and server failures retain the last successful view. Order-history reads have a 15-second deadline and expose retry without discarding previously loaded cards. Same-tab and cross-tab identity changes invalidate both order views.


Initial branch discovery uses a centered full content-area loading state with no footer or partial page content. A shared bounded branch check reuses successful results for 15 seconds across navigation, retains at most eight branch snapshots and checks again during visible activity. Requests time out after eight seconds and expose retry/branch selection. Notification header/back and unread tools share compact rows on phones, preserving accessible Back labels and 44px targets. Inbox reads and actions have eight-second deadlines with explicit retry on failure.


The phone header uses a white surface, maroon brand and neutral 44px account/language/bell controls. An icon branch selector remains accessible with its full label; a small current-branch caption replaces the large coloured pickup panel. Branch home has one primary Browse menu action plus secondary Bulk order/Branch details controls; Home reappears when viewing details. The branch-list Back action is a compact labelled icon inside the hero. During phone scrolling, bottom navigation hides and returns after 450ms idle, route changes or keyboard focus; reduced-motion users retain a stationary nav. Recommended cards explain date unavailability over the image without changing grid geometry. Regular cards retain one image message instead of duplicate chips and repeated date notes; quantity-limit and service-window details remain visible.

After successful branch discovery, temporary refresh failures retain the mounted page and its customer selections. A full-screen accessible recovery dialog blocks ordering until a fresh check succeeds, preserving existing menu dialogs and restoring their focus after retry. Initial discovery failures and confirmed branch closures retain the full-page error path. Shared API initialization backfills missing AbortSignal timeout/combination methods for older Android, Samsung Internet and iOS browsers; native methods remain untouched when available. Customer-flow deadlines and consumer cancellation continue to apply with either implementation.

## Profile history and empty carts

The enabled customer shell presents profile order history as separate white cards with readable status badges, branch, pickup/delivery date, recorded total and Details/Reorder actions. Long technical references remain in details rather than dominating the card. Pickup and bulk-request tabs stay within history; bulk requests reuse the existing authenticated quote, packing and payment controls without another shell or identity card. Logout remains on the profile overview/details, outside focused history. Mobile Profile has one Privacy and data entry and a dedicated Instagram/Facebook follow card with restrained platform colours. Empty carts use a lightweight serving-dish illustration and maroon menu action; the gentle lid/steam animation finishes after two cycles and is disabled for reduced motion. Legacy and staff styling remain separate.

## Paged history and editable reorder

Profile history reads ten owner-bound orders per server cursor page, with Previous/Next and cached previous pages. Creation-time/id cursor ordering stays stable when new orders arrive. Reorder opens a native dialog before changing the cart: current branch menu items and prices, editable piece/weight quantities, and the earliest future slot that can fulfil the whole basket. Customers can change date/time and remove unavailable items. Existing carts require explicit replacement consent; unfinished checkout/payment sessions block continuation. Continue rechecks slot, stock, prices, branch, identity and unchanged cart/pickup snapshots before saving and opening mobile checkout or the desktop pickup checkout. Price changes require another review; failed checks and cancellation preserve the original cart. No order or payment is created by Reorder.

Reorder retains the complete pickup calendar when a one-day slot recheck fails. With smart availability disabled, the existing inventory and pickup-slot APIs check the chosen date without calling the gated endpoint; the dialog exposes a bounded native date picker. Both paths preserve cancellation, explicit cart replacement and final server rechecks.

## Explicit compact pickup guidance

The compact phone menu shows “Choose pickup date & time” when there is no date or slot. A retained date without a slot stays visible with “Time not selected”; item checks clearly refer to that date. Recommended and regular items share checks against the complete live menu plus actual cart quantities, independent of search filters. Menu discovery never preselects the first slot. Compact checkout labels a saved slot and requires explicit confirmation in its picker before creating a new order or payment, including for legacy saved selections. Cancel and reload preserve the saved selection but do not grant payment readiness. Interrupted order retries continue with the original request and idempotency key.

## Premium menu reference target — visual acceptance pending (6 October 2026)

The requested three-screen reference supersedes the plain compact menu and the mandatory empty pairing/savings regions above. Below 641px, `menu-premium.css` scopes the design to the enabled contextual customer menu: white surfaces, charcoal bold headings, maroon brand/filter accents, peach editorial sweets imagery, lavender inline pairings and mint retail collections. Real branch catalogue photos drive illustrated category shortcuts and feature panels; never invent ratings, discounts or stock. Food retains spacious photo-right rows; packaged-goods categories use two-column cards. The shared shell continues to own branch switching, notifications, account, language and bottom navigation. Desktop and flag-OFF keep their existing presentation.

One compact cart dock opens checkout; optional verified offer progress appears only when a real server target exists. Success feedback is announced without obscuring the menu. Empty pairing sections collapse. Background quantity checks retain the last preview only within the same branch/date/slot/catalogue scope; exact cart checks still govern pickup confirmation and order/payment creation. Reductions stay available when stock changes. Pairing additions recheck the combined exact basket and preserve cart-aware controls for selected suggestions.

Admin → Menu → Product groups & sizes links 2–6 existing UNIT SKUs from the same branch and category under a customer-facing name. Staff can search by name/code, edit size/portion labels, reorder/remove options and preview the card. Grouping retains each SKU's prices, taxes, inventory, service hours and checkout identity; ungrouping never deletes products. Concurrent saves retain version checks. The customer bottom sheet supports simultaneous quantities of multiple pack sizes, while loose-weight items retain their existing weight selector. Search/filter matches may reveal a group, but its sheet must retain all available catalogue options, including already selected sizes.

The owner's exact reference supersedes the five coloured navigation tabs on the enabled phone menu. Its shared bottom navigation has four equally spaced tabs: Home, Menu, Orders and Profile. Use a flat, full-width white surface, small outline icons (four squares for Menu and a clipboard for Orders), grey inactive labels and maroon for the actual current route, without coloured icon tiles or active backgrounds. The green cart dock remains the menu's cart entry and sits immediately above the navigation. Other routes, desktop and flag-OFF retain their existing navigation.


Reference fidelity follow-up: the enabled phone menu centers a maroon flower wordmark, keeps the language control at the left and account/bell at the right, uses the reference lavender search/peach banner/emerald controls, and puts real cart thumbnails plus item count and total at the left of the green dock with View cart at the right. The exact original wordmark and banner illustrations are not supplied as separate assets; the vector wordmark is a reconstruction and catalogue imagery remains live product imagery. Do not describe the result as pixel-exact until all three reference states have passed rendered visual review.


## Three-screen mobile reference rebuild (7 October 2026 IST)

The enabled phone menu now puts the pickup row before lavender search, four family shortcuts where matching catalogue categories exist (Food, Sweets, Bakery, Snacks), and compact chips on the initial food view. Shortcuts switch local catalogue collections; they keep original SKU/category IDs, branch prices and authoritative availability. Unknown category names retain their own shortcut. Snacks includes dairy/drinks; its photo-first product families share one two-column collection, followed by compact photo-left snack cards and a real sweets/bakery discovery rail. Sweets hides the banner/chips and inserts lavender verified pairings directly below the selected item. Retail does not insert pairings between the two snack cards. The logo occupies the centered top header row; branch and language/bell/account controls share the second row, with language immediately beside the notification bell. Original account accessibility labels and routes remain.

Peach and mint editorial banner artwork is reconstructed from the supplied concept and shipped as WebP assets. Product/category/cart photographs always come from the live branch catalogue. Generated catalogue photos under tests/fixtures are test-only and never substitute for customer products. Currency keeps real fractional prices but omits unnecessary .00. Weighted cards show the actual minimum-weight starting price; size groups keep each SKU's price, stock and mixed-size quantities. Availability overlays must not intercept the enabled quantity-decrease action.

Visual evidence is rendered from the production build using a controlled test catalogue in all three states at 320/390/640 pixels, with a separate desktop/stock/variant regression. Do not call the result pixel-exact: the standalone original artwork/fonts/logo are unavailable, the reference's Bestsellers chip has no genuine published bestseller source (Filters remains functional), and the catalogue has no diet classification from which to assert a vegetarian marker. Counts, choices, prices, stock and available categories must remain real rather than copied from illustrative sample values. Visual acceptance stays open until the owner reviews the side-by-side evidence and these differences are resolved.


### PR #181 review acceptance gate

Banner actions, family shortcuts and the retail discovery rail share the parent browse state. Explicit category filters replace a family constraint, All clears it, and the highlighted tile reflects that same branch-scoped state. Destination scrolling runs after the filtered collection commits, including when clearing an empty-result search, and honours reduced motion.

Screenshot capture tests verify navigation and geometry; they do not assert pixel equality. Exact visual acceptance remains unresolved: header proportions, font/logo reconstruction, decorative artwork and the unavailable Bestsellers/diet metadata differ from the reference. The PR must not be described as visually approved or pixel exact, and must remain unmerged until the owner accepts actual side-by-side captures. Real catalogue prices, stock and images remain authoritative.


The owner requested a single compact mobile menu header row: wordmark left, accessible branch-pin control, then language, notification and profile aligned at the same vertical centre. All controls retain 44px touch targets at 320–640px; the header is about 52px tall. The branch name stays in its accessible label rather than creating a second header row.


### Reference fidelity follow-up

When a Food family exists and no explicit category link is supplied, its collection is the initial phone menu view and its shortcut is highlighted; All still explicitly opens the complete catalogue. Selected Sweets uses the reference heading “Sweets you’ll love” while keeping the actual category and count accessible. Count-based sweets show actual per-piece pricing; product rows show selected quantity/weight totals beneath the overlapping purchase control; grouped SKUs keep their own size labels. Retail cards omit the per-piece suffix.

Food/photo proportions, lavender pairing cards, mint banner, compact retail rows and discovery rail are tightened against the reference. Pairing placeholders and loaded cards both occupy 104px so late availability cannot move following products. Screenshot viewport aspect ratios match the reference crop, avoiding misleading bottom-navigation comparisons between different screen heights. Original artwork/font/logo and genuine Bestsellers/diet data remain unresolved; exact visual acceptance stays open.


PR #181 layout recovery: All and Filters remain accessible in every mobile collection. The public offer strip keeps a compact 64px button during loading, empty results, refresh and failure. Pairing loading, populated, empty and failed states retain the same inline region; unavailable pairings show a status and failed branch reads expose Retry pairings. Late optional results must not move subsequent product controls. These review fixes supersede the earlier empty-pairing collapse and family-specific chip hiding rules.


## Pickup-aware All menu (8 October 2026)

The owner supersedes the Food default and explicit-empty-pickup rules above. The menu starts on All unless a customer explicitly chooses a category. A fresh empty visit defaults only today’s earliest normal slot where at least one live item fits stock, preparation, service hours, booking cutoff and capacity. Priority fees and another date are never automatic. An empty old-day visit may start today; carts, same-day expired choices, retained dates and unfinished checkout attempts require an explicit choice. Saved selections remain unchanged on refresh. The menu shows eligible items before other menu items, retaining category anchors and grouped SKU identity; every size retains its own eligibility. When all items fit, the current category layout returns. Items outside service show their server reason, not sold-out wording. Unknown or failed checks block additions while preserving cart reductions. Visible minute refresh and resume checks update eligibility without changing pickup. Checkout still requires its existing explicit confirmation and authoritative rechecks.


## Payment history and first-visit ordering guide (8 October 2026)

Hosted PhonePe departure replaces the merchant Pay history entry. Confirmed payment keeps its existing replacement navigation to order details; provider-verified cancellation now replaces the cancelled checkout entry too. Payment recovery reads the order-bound server record before using a local pending snapshot, before a deliberate Pay action, and on browser-cache restoration. Checkout credentials only survive refresh within the same payment ID/provider/order. A changed attempt, provider or amount requires another deliberate review. Missing/failed reads never create another payment. Browser Back remains usable; merchant code cannot delete another origin's gateway history.

The enabled customer shell offers an unobtrusive first-visit ordering guide on home, branch selection and menu when the cart is empty and there is no pending checkout. Four optional steps explain branch, pickup/service availability, size/weight/cart, and verification/payment/collection. Starting or dismissing the invitation persists a versioned local preference; How to order in the footer reopens the guide. A native modal keeps keyboard focus, restores focus and body scrolling, fits phones and desktop, and supports Escape and Skip. It never changes the cart, branch, pickup, identity, order or payment. Checkout and order-result pages have neither the invitation nor the replay action. Staff and visual flag-OFF flows are unchanged.


## Compact ordering help (8 October 2026)

The optional guide uses a short inline first-visit invitation, then a compact native dialog: bottom sheet on phones and bottom-right card on desktop. Small inline icons, concise copy and light dimming keep the app visible. The first invitation exposure itself is remembered, even without a click, so app reopening never repeats it. Close, outside tap and Escape dismiss immediately; dismissal persists and the footer can reopen it. Close and step actions stay visible while long or enlarged text scrolls inside the content region. Payment and checkout behavior remain unchanged.


## Action-driven first-use walkthrough (8 October 2026)

The owner's interactive direction supersedes the static instruction cards. Optional, nonmodal hints highlight existing enabled controls: branch selection, menu navigation, explicit pickup confirmation, successful item addition and cart review. Actual state changes advance the walkthrough; help never selects a branch, changes pickup, adds food, submits orders or opens payment automatically. Existing popovers and dialogs temporarily hide the hint. Progress survives client navigation and refresh for up to 30 minutes; completion, Close or Escape persist dismissal and stop future automatic prompts. The existing first-exposure preference is retained, and manual footer replay stays available. Checkout/cart entry ends the walkthrough; payment/result routes have no guide. Hindi copy, narrow-screen positioning and actual stock/pickup validation remain required.


## Soonest pickup mode (8 October 2026)

The owner supersedes today's-only automatic default. A fresh empty menu selects the earliest verified normal pickup within the branch booking window, including future dates; capacity discovery alone never promises item availability. The single shared pickup row displays Today/Tomorrow plus actual date and time, supports manual change, and distinguishes Soonest pickup. Automatic mode advances only when its slot no longer fits, while the cart is empty and checkout is not pending. Manual selection or the first item addition fixes pickup persistently; clearing the cart does not reactivate automation. Failed verification is distinct from a successfully checked empty booking window. Retained legacy choices remain fixed. Menu All, eligible-first grouping, server service/stock safeguards, explicit checkout confirmation, Hindi, staff and flag-OFF behavior remain required.

Server-confirmed paid-cart cleanup releases Soonest pickup for the next ordering session only when the completed order still owns the stored branch, slot and date intent. A later manual preference or unrelated cart is retained. This differs from an explicit customer cart clear, which retains the fixed pickup.

Open size pickers bind to the pickup visible when opened. An expired or replaced pickup blocks additions inside the popup with English/Hindi guidance to close it and review the shared pickup; reductions remain available. Payment-only paid-cart recovery retains its fingerprint until verified order details identify the completed branch and slot. Cleanup preserves later pickup preferences.

Date-only recovery (8 October 2026): an empty menu with a retained date but no confirmed slot resumes Soonest pickup, including older fixed-mode records bound to an empty pickup. It selects both the earliest verified date and normal time. This supersedes retaining incomplete date-only preferences. Confirmed pickups, malformed saved state, fixed mode bound to a previous confirmed pickup, nonempty carts and pending checkout remain protected. Opening the picker still pauses automation; a late result cannot overwrite a newly confirmed pickup. While recovery runs, the shared row shows Finding soonest pickup rather than presenting the old date as a complete selection.

## October 10 configurable recognition and menu controls

Admin → Rewards owns each badge's name, description, completed paid order count, minimum discounted product subtotal and extra coin percentage. Legacy thresholds migrate with zero bonus. Customers see server-calculated progress, the qualifying amount and one highest-tier benefit. The aligned circular medallion tick is earned recognition, separate from identity/payment verification. A bounded optional read after launch can show an unacknowledged achievement once across devices; it never runs during checkout, order recovery or another modal. Gold, silver and maroon accents, a maroon Continue action and reduced-motion support follow the approved preview. Orders reward guidance reads separately from history and uses the actual catalogue's amount and percentage limits.

The enabled phone menu keeps pickup controls and search beneath the measured shared header while scrolling. A blocked Add remains disabled; pointer intent and an accessible Change pickup date action highlight the existing pickup control. Any scroll, wheel or touch move clears attention immediately, without changing the saved slot or adding the item. Standalone Back gestures continue clicking the guarded Back link, with feedback confined to that control; the order page itself is never translated. Initial HTML includes the shared phone brand before hydration, preserving the payment/order-detail and staff bypasses.

## October 10 compact pickup header correction

On the enabled phone menu, the full pickup card, search, category tiles and filters remain in normal document flow. After the pickup card leaves view, its date/time and search action replace the contents of the shared header at the same height. The original card stays in flow; separated enter/exit thresholds avoid oscillation. Returning to the top restores the brand/actions. Compact pickup opens the same authoritative picker; search returns to the existing input. Invalid/expired pickup is clearly labelled; scrolling immediately clears attention. Desktop and flag-OFF keep the shared header unchanged.

Compact header polish: keep both header layers mounted, with short opacity/4px motion transitions in both directions and fixed header geometry. Hidden controls are inert immediately; reduced motion switches without animation. Availability-error retry repeats the menu check instead of opening discovery. The picker restores focus to its opening control without moving the menu.

## October 11 personal profile and saved places

With the customer design enabled, profile details use a lavender/peach personal identity card, a verified phone marker and an optional first-name invitation framed around recognising a pickup order. The account overview offers name and saved-place steps without blocking orders or rewards. Home/Work/Other place cards have explicit edit/remove controls, confirmation before removal and structured locality/PIN inputs. Saved addresses are explicitly for future delivery planning; coverage is never promised. Location suggestions remain opt-in and require review and Save. Existing verified-account APIs persist data across devices; failed saves preserve drafts. Flag-OFF keeps the previous account presentation.

Location results must be ignored after the address draft or editing target changes. An identical address create retry returns the existing place under the verified-subject lock, including at the five-place limit. An uncertain save is described as unconfirmed rather than a definite failure.

### Bounded order history and review contrast

Verified Orders and Profile history share bounded cursor pages. The URL retains filters and position, and detail/review links return to that exact history route. Render only the current page; return ratings with summaries instead of fetching one review per history card. Keep an h1 on the standalone Orders page, readable short order references, labelled status cues, and a manual refresh for desktop and flag-OFF layouts. Modern hero gradients remain feature-scoped; primary review actions use white text on solid dark maroon, and secondary text/star outlines use dark ink. Verify 320px, 390px and desktop, including a rating edit from page 6 and failure recovery without resetting navigation.

## October 21 customer notification and privacy choices

The enabled shared shell uses compact white permission cards, maroon selected radio choices, a muted example notification and readable green informational summaries. Native On/Off radios retain fieldset legends, keyboard controls, visible focus and at least 44px touch targets. Optional marketing, reminders and area insights remain distinct choices. PWA invitations are inline and dismissible, repeat on a new visit until registration, and never interrupt checkout or order recovery. Browser/OS permission dialogs cannot be restyled. Flag-OFF retains legacy checkbox presentation and existing backend consent rules.

## October 21 festive category carousel

The owner replaces the single Diwali menu promotion with one contained, manually swiped banner carousel. In the enabled customer shell, one published banner with a valid category action reuses its saved artwork and translated copy for up to eight distinct live branch category destinations, starting with its configured action. Two or more published banners retain their authored ordering, copy and destinations. Missing or invalid destinations do not synthesize promotions. Native horizontal scroll snap, arrows, reachable dot controls, keyboard navigation, inactive-slide focus isolation and reduced-motion support keep navigation predictable without automatic movement or page-wide horizontal scrolling. Desktop and mobile share the component; legacy presentation stays stacked. Published media, schedules and branch scope remain authoritative.

## October 28 returning-visitor branch context and order filters

Keep the editorial homepage hero first. Returning-visitor actions follow the hero
as one compact selected-branch panel, with a clear menu/cart destination and the
shared cart-safe branch switcher. Multiple configured branches do not produce
multiple return panels or merge branch menus. The branch gallery remains the
first-visit chooser. Home shortcuts retain saved-dish and guarded reorder access.
Order-history date controls use bounded grid columns and border-box sizing, with
one column on very narrow phones; native date editors must remain inside their
labels. Search retains the shared surface without a nested white input block.

## Compact Orders and desktop discovery follow-up

On phones, order history prioritises the actual order cards: use a compact heading,
a single scrollable row of status choices and a collapsible date-range control.
Date filters provide explicit start/end and whole-range clear actions; clearing
preserves branch, search and status while returning to the first cursor page.
Optional coin guidance follows the order list instead of displacing it.
Desktop branch discovery separates photos from copy and centres one branch or a
two-column multi-branch gallery; existing mobile cards remain unchanged.

## Compact dish cards (October 28)

Modern menu cards open details from a full-card native button, with independent Save,
review and ordering controls above it. Grouped cards open their existing size picker.
Do not nest interactive elements or make sold-out dishes impossible to inspect. On
phones use the same photo/action lane for grouped and single dishes, compact natural
copy height, 44px ordering targets and restrained emerald/cream surfaces. Hindi
starting prices place the amount before “से”. Legacy storefront remains unchanged.

The compact header search opens a modal draft without scrolling the background or
changing the active menu filter. Close/Escape discard the draft and restore the
original browsing position and trigger focus. Only explicit submission or choosing
a suggestion applies the filter and reveals matching dishes. Draft typing does
not persist recent searches. Keep branch, pickup and cart unchanged.

## Landing exploration and menu touch feedback (October 29)

Scroll to explore reveals the selected-branch shortcuts before the branch gallery;
with no selected branch it reveals the gallery. Menu Add buttons and explicit dish,
size and quantity popup Close buttons request one short, best-effort vibration.
Full-card details, Save, quantity steppers and keyboard/backdrop dismissal stay quiet.
Unsupported/blocked vibration never changes ordering; reduced motion suppresses it.
Dish, size and quantity sheets slide/fade on entry and exit while retaining their
modal focus and scroll protection until dismissal finishes. Reduced motion skips
these transitions. No native iPhone haptic guarantee or hidden form controls.

## Food detail sheet refinement (October 29)

Modern menu dish/size/quantity sheets use a labelled circular Close above the white
surface. Keep the title and action footer outside the independently scrolling content;
hide its visual scrollbar without disabling touch, wheel or keyboard scrolling. The
Close target remains at least 44px, visible on short viewports and focusable. Legacy
and non-menu overlays preserve their existing layout. App-exclusive meal direction
is recorded in app-exclusive-meals.md; that document records the implementation contract and current operational limits.

## Automatic meal prices (October 30)

Meal cards and builders show actual branch dish totals as the comparison price,
with a strikethrough and a yellow discounted price consistent with menu dishes.
Starting prices use the cheapest required options, and the builder updates prices
with selected portions, quantity and the per-meal discount cap. Existing fixed
meals keep their price formula. Admin-created meals default to selected-dish
pricing and omit manual base/upgrade fields in that mode.

## October 31 pickup discovery and menu discovery motion

Empty-cart pickup selection uses branch capacity and booking windows, independent
of dish inventory. Item availability remains at dish/meal-choice level for the chosen
time. Existing carts and checkout still require full inventory and preparation checks.
Published menu campaigns lead the menu, above pickup and filter controls. Meal and
campaign carousels support manual swipe, timed advance, dots and pause controls;
stop auto-advance offscreen, in background tabs, during modal/keyboard/pointer
interaction and for reduced motion. Hide the meal rail scrollbar, preserving scrolling.
A colourful animated Build a meal shortcut beside Filters clears browse filters and
reveals the meal cards. Its labels do not claim unconfigured savings or prices.

## November 2 discovery refinement
Modern campaign/meal rails lead with dots and swipe; rotation controls are available
on keyboard focus. Choosing a dot pauses rotation for six seconds, then resumes automatically;
keyboard focus, explicit pause and reduced motion continue to prevent rotation. Category navigation opens
a bounded panel above its existing floating action; the action becomes Close.
The native modal retains scroll locking, Escape/backdrop dismissal and focus return.
Recommendation price and Add controls occupy separate grid rows. Review stars
request bounded server-filtered comment pages; customer names stay opt-in.
Visual scrollbars are hidden while touch, wheel and keyboard scrolling remain.

Recommendation rails reserve the same minimum space for loading, populated, empty
and failed responses, including a retry that supplies cards. Price and Add rows
remain separate; cards can grow naturally for larger text.
