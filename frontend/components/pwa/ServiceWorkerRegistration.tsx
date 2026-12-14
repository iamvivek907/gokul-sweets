"use client";

import {
    useEffect, useState
} from "react";


export default function ServiceWorkerRegistration() {
    const [waiting, setWaiting] = useState(false);

    useEffect(() => {

        if (
            !(
                "serviceWorker"
                in navigator
            )
        ) {
            return;
        }


        /*
         * IMPORTANT:
         *
         * Do not keep our PWA service worker active
         * while running Next.js development mode.
         *
         * It can interfere with Turbopack/HMR and
         * App Router navigation because it may serve
         * cached frontend assets or navigations.
         */
        if (
            process.env.NODE_ENV
            !== "production"
        ) {

            async function cleanupDevelopmentPwa() {

                try {

                    const registrations =
                        await navigator
                            .serviceWorker
                            .getRegistrations();


                    await Promise.all(
                        registrations.map(
                            registration =>
                                registration.unregister()
                        )
                    );


                    const cacheNames =
                        await caches.keys();


                    const gokulCaches =
                        cacheNames.filter(
                            cacheName =>
                                cacheName.startsWith(
                                    "gokul-"
                                )
                        );


                    await Promise.all(
                        gokulCaches.map(
                            cacheName =>
                                caches.delete(
                                    cacheName
                                )
                        )
                    );


                    console.info(
                        "Development PWA caches and service workers cleared."
                    );

                } catch (error) {

                    console.warn(
                        "Unable to clean development PWA state:",
                        error
                    );
                }
            }


            void cleanupDevelopmentPwa();

            return;
        }


        /*
         * Production only.
         */
        let active = true;
        let registration: ServiceWorkerRegistration | undefined;
        let installing: ServiceWorker | null = null;

        function inspect() {
            if (active) setWaiting(Boolean(registration?.waiting && navigator.serviceWorker.controller));
        }
        function watchInstall() {
            installing?.removeEventListener("statechange", inspect);
            installing = registration?.installing ?? null;
            installing?.addEventListener("statechange", inspect);
            inspect();
        }

        async function registerServiceWorker() {

            try {

                registration = await navigator
                    .serviceWorker
                    .register(
                        "/sw.js",
                        {
                            scope: "/"
                        }
                    );


                if (!active) return;
                registration.addEventListener("updatefound", watchInstall);
                navigator.serviceWorker.addEventListener("controllerchange", inspect);
                watchInstall();

            } catch (error) {

                console.error(
                    "Service worker registration failed:",
                    error
                );
            }
        }


        void registerServiceWorker();
        return () => {
            active = false;
            registration?.removeEventListener("updatefound", watchInstall);
            installing?.removeEventListener("statechange", inspect);
            navigator.serviceWorker.removeEventListener("controllerchange", inspect);
        };

    }, []);

    return waiting ? <p role="status" className="border-b bg-white px-4 py-2 text-center text-sm text-stone-700">
        An update is ready. Finish your current task, then close and reopen all Gokul windows to update.
    </p> : null;
}