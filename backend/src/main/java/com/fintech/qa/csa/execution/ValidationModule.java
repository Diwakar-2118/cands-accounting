package com.fintech.qa.csa.execution;

import java.util.List;

/** A validation module. Implementations must never write to the source database. */
public interface ValidationModule {

    /** Modules this bean produces runs for (e.g. one inventory engine serves reports and files). */
    List<ModuleName> names();

    ModuleRun run(ModuleName name, ExecutionContext ctx);
}
