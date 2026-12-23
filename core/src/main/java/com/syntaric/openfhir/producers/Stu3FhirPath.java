package com.syntaric.openfhir.producers;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.fhirpath.FhirPathExecutionException;
import ca.uhn.fhir.fhirpath.IFhirPath;
import ca.uhn.fhir.fhirpath.IFhirPathEvaluationContext;
import ca.uhn.fhir.i18n.Msg;
import java.util.List;
import java.util.Optional;
import org.hl7.fhir.dstu3.fhirpath.ExpressionNode;
import org.hl7.fhir.dstu3.fhirpath.FHIRPathEngine;
import org.hl7.fhir.dstu3.fhirpath.FHIRPathUtilityClasses.FunctionDetails;
import org.hl7.fhir.dstu3.fhirpath.IHostApplicationServices;
import org.hl7.fhir.dstu3.fhirpath.TypeDetails;
import org.hl7.fhir.dstu3.hapi.ctx.HapiWorkerContext;
import org.hl7.fhir.dstu3.model.Base;
import org.hl7.fhir.dstu3.model.IdType;
import org.hl7.fhir.dstu3.model.Identifier;
import org.hl7.fhir.dstu3.model.ValueSet;
import org.hl7.fhir.exceptions.FHIRException;
import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.utilities.fhirpath.FHIRPathConstantEvaluationMode;

/**
 * FHIRPath on STU3, in place of HAPI's {@code FhirPathDstu3}. That one calls
 * {@link IFhirPathEvaluationContext#resolveReference} without the Reference being resolved, which the engine needs to
 * get at the resource linked to it, so {@code resolve()} found nothing. Otherwise it behaves the same, down to the
 * error codes. It can go once HAPI passes the Reference on, as it does on the other versions.
 */
class Stu3FhirPath implements IFhirPath {

    private final FHIRPathEngine engine;

    Stu3FhirPath(final FhirContext fhirContext) {
        engine = new FHIRPathEngine(new HapiWorkerContext(fhirContext, fhirContext.getValidationSupport()));
    }

    @Override
    public <T extends IBase> List<T> evaluate(final IBase input, final String path, final Class<T> returnType) {
        final ExpressionNode expression;
        try {
            expression = engine.parse(path);
        } catch (final FHIRException e) {
            throw new FhirPathExecutionException(Msg.code(2408) + e, e);
        }
        return evaluate(input, expression, returnType);
    }

    @Override
    public <T extends IBase> List<T> evaluate(final IBase input, final IParsedExpression parsed,
                                              final Class<T> returnType) {
        return evaluate(input, ((ParsedExpression) parsed).node(), returnType);
    }

    @SuppressWarnings("unchecked")
    private <T extends IBase> List<T> evaluate(final IBase input, final ExpressionNode expression,
                                               final Class<T> returnType) {
        final List<Base> result;
        try {
            result = engine.evaluate((Base) input, expression);
        } catch (final FHIRException e) {
            throw new FhirPathExecutionException(Msg.code(607) + e, e);
        }
        for (final Base next : result) {
            if (!returnType.isInstance(next)) {
                throw new FhirPathExecutionException(Msg.code(608) + "FHIRPath expression returned unexpected type "
                        + next.getClass().getSimpleName() + " - Expected " + returnType.getName());
            }
        }
        return (List<T>) result;
    }

    @Override
    public <T extends IBase> Optional<T> evaluateFirst(final IBase input, final String path,
                                                       final Class<T> returnType) {
        return evaluate(input, path, returnType).stream().findFirst();
    }

    @Override
    public <T extends IBase> Optional<T> evaluateFirst(final IBase input, final IParsedExpression parsed,
                                                       final Class<T> returnType) {
        return evaluate(input, parsed, returnType).stream().findFirst();
    }

    @Override
    public IParsedExpression parse(final String expression) {
        return new ParsedExpression(engine.parse(expression));
    }

    @Override
    public void setEvaluationContext(final IFhirPathEvaluationContext evaluationContext) {
        engine.setHostServices(new HostServices(evaluationContext));
    }

    private record ParsedExpression(ExpressionNode node) implements IParsedExpression {
    }

    /** Resolves references through the evaluation context; like HAPI's, it offers nothing else. */
    private record HostServices(IFhirPathEvaluationContext evaluationContext) implements IHostApplicationServices {

        @Override
        public Base resolveReference(final FHIRPathEngine engine, final Object appContext, final String url,
                                     final Identifier identifier, final Base reference) {
            return (Base) evaluationContext.resolveReference(new IdType(url), reference);
        }

        @Override
        public List<Base> resolveConstant(final FHIRPathEngine engine, final Object appContext, final String name,
                                          final FHIRPathConstantEvaluationMode mode) {
            return null;
        }

        @Override
        public TypeDetails resolveConstantType(final FHIRPathEngine engine, final Object appContext,
                                               final String name, final FHIRPathConstantEvaluationMode mode) {
            return null;
        }

        @Override
        public boolean log(final String argument, final List<Base> focus) {
            return false;
        }

        @Override
        public FunctionDetails resolveFunction(final FHIRPathEngine engine, final String functionName) {
            return null;
        }

        @Override
        public TypeDetails checkFunction(final FHIRPathEngine engine, final Object appContext,
                                         final String functionName, final TypeDetails focus,
                                         final List<TypeDetails> parameters) {
            return null;
        }

        @Override
        public List<Base> executeFunction(final FHIRPathEngine engine, final Object appContext,
                                          final List<Base> focus, final String functionName,
                                          final List<List<Base>> parameters) {
            return null;
        }

        @Override
        public boolean conformsToProfile(final FHIRPathEngine engine, final Object appContext, final Base item,
                                         final String url) {
            return false;
        }

        @Override
        public ValueSet resolveValueSet(final FHIRPathEngine engine, final Object appContext, final String url) {
            return null;
        }

        @Override
        public boolean paramIsType(final String name, final int index) {
            return false;
        }
    }
}
