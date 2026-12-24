"use client";

import {useEffect, useState} from "react";
import {getActiveBranches} from "@/services/branchApi";
import {getAdminBranches} from "@/services/adminBranchesApi";
import type {AdminProfile} from "@/types/admin";

type BranchOption = {id: number; name: string};

/** Owners have global branch access without explicit staff branch assignments. */
export function useAdminBranchOptions(profile: AdminProfile | null, authorization: string | null) {
    const staffId = profile?.staffId;
    const owner = profile?.roleName === "OWNER_ADMIN";
    const [revision, setRevision] = useState(0);
    const [directory, setDirectory] = useState<{
        staffId: number; owner: boolean; branches?: BranchOption[]; error?: string;
    }>();

    useEffect(() => {
        if (!staffId || !authorization) return;
        const controller = new AbortController();
        const request = owner ? getAdminBranches(authorization, controller.signal) : getActiveBranches(controller.signal);
        void request.then(branches => {
            if (!controller.signal.aborted) setDirectory({staffId, owner, branches});
        }).catch(() => {
            if (!controller.signal.aborted) setDirectory({staffId, owner, error: "Could not load branches."});
        });
        return () => controller.abort();
    }, [owner, staffId, authorization, revision]);

    const assigned = (profile?.branchIds ?? []).map(id => ({id, name: `Branch ${id}`}));
    const current = directory?.staffId === staffId && directory?.owner === owner ? directory : undefined;
    const namedAssigned = assigned.map(branch => ({...branch, name: current?.branches?.find(item => item.id === branch.id)?.name ?? branch.name}));
    return {
        branches: owner ? current?.branches ?? assigned : namedAssigned,
        error: owner ? current?.error : undefined,
        retry: () => setRevision(value => value + 1),
    };
}
