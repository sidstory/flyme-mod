package com.smice.theme;

final class ThemeTrialMixPolicy {
    static final String THEME_URI =
            "content://com.meizu.customizecenter.dao.ThemeContentProvider/theme";
    private static final String ORIGINAL_TAIL =
            " AND ((PATH LIKE ? AND MZOS = ?) OR PATH LIKE ? OR PATH LIKE ?)";
    private static final String MIX_TAIL =
            " AND (((PATH LIKE ? OR PATH LIKE ?) AND MZOS = ?) OR PATH LIKE ? OR PATH LIKE ?)";

    private ThemeTrialMixPolicy() {}

    static Query expand(String selection, String[] arguments, String trialDirectory,
                        int componentCount) {
        String root = trialRoot(trialDirectory);
        if (selection == null || arguments == null || root == null
                || componentCount <= 0 || componentCount != arguments.length - 4) {
            return null;
        }
        String purchased = arguments[componentCount];
        if (purchased == null || !purchased.endsWith("/Themes%")
                || !root.equals(purchased.substring(0, purchased.length() - "Themes%".length())
                        + "TrialThemes")
                || !"/custom/meizu/theme/mtpks/%".equals(arguments[componentCount + 2])
                || !"/system/customizecenter/theme/mtpks%".equals(arguments[componentCount + 3])) {
            return null;
        }
        StringBuilder components = new StringBuilder("(");
        for (int i = 0; i < componentCount; i++) {
            String item = arguments[i];
            if (item == null || !item.startsWith("%") || !item.endsWith(";%")) return null;
            if (i != 0) components.append(" OR ");
            components.append("ITEMS LIKE ?");
        }
        components.append(')');
        // Do not relax a new/unknown query shape or remove component/version constraints.
        if (!selection.equals(components + ORIGINAL_TAIL)) return null;

        String[] expanded = new String[arguments.length + 1];
        System.arraycopy(arguments, 0, expanded, 0, componentCount + 1);
        expanded[componentCount + 1] = root + "/%";
        System.arraycopy(arguments, componentCount + 1, expanded, componentCount + 2,
                arguments.length - componentCount - 1);
        return new Query(components + MIX_TAIL, expanded);
    }

    static boolean isTrialPath(String path, String trialDirectory) {
        String root = trialRoot(trialDirectory);
        if (path == null || root == null || !path.startsWith(root + "/")) return false;
        String relative = path.substring(root.length() + 1);
        if (relative.isEmpty()) return false;
        for (String part : relative.split("/", -1)) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)
                    || ".download".equals(part)) return false;
        }
        return true;
    }

    private static String trialRoot(String directory) {
        if (directory == null) return null;
        while (directory.endsWith("/")) directory = directory.substring(0, directory.length() - 1);
        if (!directory.startsWith("/") || !directory.endsWith("/TrialThemes")) return null;
        for (String part : directory.substring(1).split("/", -1)) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) return null;
        }
        return directory;
    }

    static final class Query {
        final String selection;
        final String[] arguments;

        Query(String selection, String[] arguments) {
            this.selection = selection;
            this.arguments = arguments;
        }
    }

    static final class Scope {
        private final ThreadLocal<Integer> counts = new ThreadLocal<>();

        int current() {
            Integer count = counts.get();
            return count == null ? 0 : count;
        }

        Integer enter(int componentCount) {
            Integer previous = counts.get();
            counts.set(componentCount);
            return previous;
        }

        void restore(Integer previous) {
            if (previous == null) counts.remove();
            else counts.set(previous);
        }
    }
}
