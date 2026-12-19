"use client";

import {useEffect, useState} from "react";
import {getAdminBranches} from "@/services/adminBranchesApi";
import type {AdminProfile} from "@/types/admin";

type BranchOption = {id: number; name: string};

/** Owners have global branch access without explicit staff branch assignments. */
export function useAdminBranchOptions(profile: AdminProfile | null, authorization: string | null) {
    const staffId = profile?.staffId;
    const owner = profile?.roleName === "OWNER_ADMIN";
    const [revision, setRevision] = useState(0);
    const [directory, setDirectory] = useState<{
        staffId: number; branches?: BranchOption[]; error?: string;
    }>();

    useEffect(() => {
        if (!owner || !staffId || !authorization) return;
        const controller = new AbortController();
        void getAdminBranches(authorization, controller.signal).then(branches => {
            if (!controller.signal.aborted) setDirectory({staffId, branches});
        }).catch(() => {
            if (!controller.signal.aborted) setDirectory({staffId, error: "Could not load branches."});
        });
        return () => controller.abort();
    }, [owner, staffId, authorization, revision]);

    const assigned = (profile?.branchIds ?? []).map(id => ({id, name: `Branch ${id}`}));
    const current = owner && directory?.staffId === staffId ? directory : undefined;
    return {
        branches: current?.branches ?? assigned,
        error: current?.error,
        retry: () => setRevision(value => value + 1),
    };
}
