package net.cumba.corej.core;

import java.lang.reflect.Method;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;

/**
 * Runs each test method of the class it extends on a thread of its own, so the exceptions the code
 * under test throws and catches record a short stack.
 *
 * <p>
 * Creating an exception costs a walk over the stack it records, and the walk grows with the stack.
 * The differential and equivalence tests that carry this extension drive code that throws and
 * catches millions of exceptions as part of its normal answers (a number parse that rejects a text,
 * a date parse that rejects a form, a datatable conversion that refuses a value): under the test
 * runner's stack those walks are most of their run time, and a mutation tester re-runs such a test
 * for every mutant that reaches it, under a deeper stack still. The test body runs unchanged (the
 * same calls in the same order, with the same assertions); only the thread differs, the way JUnit's
 * own separate-thread timeout mode proceeds an invocation. A failure of the body is rethrown on the
 * calling thread.
 * </p>
 *
 * <p>
 * The wait for the body is not bounded here: a body that does not end is the runner's timeout to
 * judge, exactly as when it ran inline.
 * </p>
 */
public final class ShallowStackExtension implements InvocationInterceptor
{

    @Override
    public void interceptTestMethod(Invocation<@Nullable Void> aInvocation,
            ReflectiveInvocationContext<Method> aInvocationContext,
            ExtensionContext aExtensionContext)
        throws Throwable
    {
        proceedOnAThreadOfItsOwn(aInvocation, aExtensionContext);
    }


    @Override
    public void interceptTestTemplateMethod(Invocation<@Nullable Void> aInvocation,
            ReflectiveInvocationContext<Method> aInvocationContext,
            ExtensionContext aExtensionContext)
        throws Throwable
    {
        proceedOnAThreadOfItsOwn(aInvocation, aExtensionContext);
    }


    private static void proceedOnAThreadOfItsOwn(Invocation<@Nullable Void> aInvocation,
            ExtensionContext aExtensionContext)
        throws Throwable
    {
        @Nullable
        Throwable[] failure = new Throwable[1];
        Thread body = new Thread(() ->
        {
            try
            {
                aInvocation.proceed();
            }
            catch (Throwable t)
            {
                failure[0] = t;
            }
        }, "shallow-stack " + aExtensionContext.getUniqueId());
        body.setDaemon(true);
        body.start();
        body.join();
        Throwable thrown = failure[0];
        if (thrown != null)
        {
            throw thrown;
        }
    }
}
