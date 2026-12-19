package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionSpec;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.PackageIntrospector;
import com.oneofficeautomation.sdk.SecureString;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Runs one toolkit action by its toolkit class and action id, through the SDK's own description of actions
 * (PackageIntrospector), the way the runner does. The Try and Ask boxes (RU-079) use it so this module does not depend
 * on the toolkits or the runner when it is built: they are on One CommandCenter's class path at run time only, as they
 * are for the kernel (extra-modular rule, 9 Dec 2026).
 */
final class ToolkitCall {
    static final String SKILLS = "com.oneofficeautomation.packages.AiSkillsPackage";
    static final String KNOWLEDGE = "com.oneofficeautomation.packages.KnowledgePackage";
    private static final String VAULT = "com.oneofficeautomation.runner.CredentialVault";
    private static final Map<String, Object[]> LOADED = new ConcurrentHashMap<>();   // class name -> {instance, info}

    private ToolkitCall() { }

    /** Runs the action with inputs by name; an input not given takes its default (a number or yes/no) or stays empty. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> run(String toolkit, String action, ActionContext a, Map<String, Object> in) {
        Object[] t = LOADED.computeIfAbsent(toolkit, ToolkitCall::load);
        ActionSpec spec = ((PackageIntrospector.PackageInfo) t[1]).actions().get(action);
        if (spec == null) throw unavailable(toolkit + " has no action " + action);
        Method m = spec.method();
        Class<?>[] types = m.getParameterTypes();
        Object[] args = new Object[types.length];
        args[0] = a;
        for (int i = 1; i < types.length; i++) {
            ActionSpec.InputSpec s = spec.inputs().get(i - 1);
            args[i] = convert(in.containsKey(s.name()) ? in.get(s.name()) : null, s.defaultValue(), types[i]);
        }
        try {
            return (Map<String, Object>) m.invoke(t[0], args);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException r) throw r;
            throw new OoaException("AI.TRY_FAILED", "The try stopped: " + e.getCause(), "Try again; if it keeps failing, tell your administrator.");
        } catch (IllegalAccessException e) {
            throw unavailable(e.toString());
        }
    }

    /** A credential vault for the action that reads keys through the given function only (the runner's vault interface, made here). */
    static Object vault(Function<String, SecureString> read) {
        Class<?> vi;
        try { vi = Class.forName(VAULT, true, ToolkitCall.class.getClassLoader()); }
        catch (ClassNotFoundException e) { throw unavailable("the runner is not on the class path"); }
        InvocationHandler h = (proxy, m, args) -> switch (m.getName()) {
            case "getSecret" -> read.apply((String) args[0]);
            case "toString" -> "try-vault";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> {
                if (m.isDefault()) yield InvocationHandler.invokeDefault(proxy, m, args);
                throw new UnsupportedOperationException(m.getName());
            }
        };
        return Proxy.newProxyInstance(vi.getClassLoader(), new Class<?>[]{vi}, h);
    }

    private static Object[] load(String toolkit) {
        try {
            Class<?> c = Class.forName(toolkit, true, ToolkitCall.class.getClassLoader());
            return new Object[]{c.getDeclaredConstructor().newInstance(), PackageIntrospector.inspect(c)};
        } catch (ReflectiveOperationException | LinkageError e) {
            throw unavailable("the AI toolkits are not installed (" + e + ")");
        }
    }

    private static Object convert(Object v, Object def, Class<?> type) {
        if (v == null && def != null && (type.isPrimitive() || Number.class.isAssignableFrom(type) || type == Boolean.class)) v = String.valueOf(def).replace("\"", "");
        if (type == int.class || type == Integer.class) {
            Integer n = v instanceof Number x ? Integer.valueOf(x.intValue()) : parse(v, Integer::valueOf);
            return n != null ? n : type.isPrimitive() ? (Object) 0 : null;   // Object: a null stays null, never unboxed
        }
        if (type == double.class || type == Double.class) {
            Double n = v instanceof Number x ? Double.valueOf(x.doubleValue()) : parse(v, Double::valueOf);
            return n != null ? n : type.isPrimitive() ? (Object) 0.0 : null;   // Object: a null stays null, never unboxed
        }
        if (type == long.class || type == Long.class) {
            Long n = v instanceof Number x ? Long.valueOf(x.longValue()) : parse(v, Long::valueOf);
            return n != null ? n : type.isPrimitive() ? (Object) 0L : null;   // Object: a null stays null, never unboxed
        }
        if (type == java.math.BigDecimal.class) {   // number inputs of the toolkits (min_score, amounts): a default comes as text
            if (v instanceof java.math.BigDecimal x) return x;
            if (v instanceof Number x) return new java.math.BigDecimal(x.toString());
            return parse(v, java.math.BigDecimal::new);
        }
        if (type == boolean.class || type == Boolean.class) {
            Boolean b = v instanceof Boolean x ? x : v == null || String.valueOf(v).isBlank() ? null : Boolean.valueOf(String.valueOf(v).strip());
            return b != null ? b : type.isPrimitive() ? (Object) Boolean.FALSE : null;
        }
        if (type == String.class) return v == null ? null : String.valueOf(v);
        return v;
    }

    private static <T> T parse(Object v, Function<String, T> f) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        try { return f.apply(String.valueOf(v).strip()); } catch (NumberFormatException e) { return null; }
    }

    private static OoaException unavailable(String why) {
        return new OoaException("AI.TRY_UNAVAILABLE", "Trying is not available on this server: " + why,
            "Ask an administrator to check that the AI toolkits are installed with One CommandCenter.");
    }
}
