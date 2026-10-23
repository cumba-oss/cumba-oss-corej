package net.cumba.corej.core.run;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The Mockito-free dynamic-proxy fake the run tests build their managers, library references and
 * members from ({@link TsTestSupport}, {@link StudyValidationServiceLogTest}): {@code equals} is
 * identity, {@code hashCode} the identity hash, every other call is the {@link Answer}'s, and an
 * answer of {@code null} falls back to {@code "<Type>@fake"} for {@code toString} and to the return
 * type's empty value otherwise.
 */
final class ProxyFakes
{

    private ProxyFakes()
    {
    }

    /** What a fake answers for one call; {@code null} falls back to the type's empty answer. */
    @FunctionalInterface
    interface Answer
    {

        /**
         * The answer to one call.
         *
         * @param aMethod
         *            the called method
         * @param aArgs
         *            its arguments, an empty array for a no-argument call
         * @return the answer, or {@code null} for the fallback
         */
        @Nullable
        Object answer(Method aMethod, Object[] aArgs);
    }

    /** A proxy of {@code aType} answering through {@code aAnswer}. */
    @SuppressWarnings("unchecked")
    static <T> T fake(Class<T> aType, Answer aAnswer)
    {
        return (T) Proxy.newProxyInstance(ProxyFakes.class.getClassLoader(), new Class<?>[]
        {
                aType
        }, (proxy, method, args) ->
        {
            Object[] a = args == null ? new Object[0] : args;
            Object answer = switch (method.getName())
            {
            case "equals" -> proxy == a[0];
            case "hashCode" -> System.identityHashCode(proxy);
            default -> aAnswer.answer(method, a);
            };
            if (answer == null && "toString".equals(method.getName()))
            {
                return aType.getSimpleName() + "@fake";
            }
            return answer != null ? answer : emptyAnswer(method.getReturnType());
        });
    }


    /** The empty value of a return type: {@code false}, zero, empty, or {@code null}. */
    static @Nullable Object emptyAnswer(Class<?> aType)
    {
        if (aType == boolean.class)
        {
            return false;
        }
        if (aType == int.class)
        {
            return 0;
        }
        if (aType == long.class)
        {
            return 0L;
        }
        if (aType == Optional.class)
        {
            return Optional.empty();
        }
        if (aType == Stream.class)
        {
            return Stream.empty();
        }
        if (aType == List.class)
        {
            return List.of();
        }
        return null;
    }
}
