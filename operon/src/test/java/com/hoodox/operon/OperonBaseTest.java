package com.hoodox.operon;

import org.springframework.context.ApplicationContext;
import org.springframework.context.support.ClassPathXmlApplicationContext;

import com.hoodox.commons.exceptions.BaseSystemException;
import com.hoodox.operon.workflow.Operon;
import com.hoodox.operon.workflow.WorkflowEngine;

public class OperonBaseTest {
	
	private WorkflowEngine workflowEngine;
	
	protected void initialise() throws Exception {
		// -Ppostgres sets operon.db=postgres; otherwise the MySQL wiring, as before
		String dataAccess = "postgres".equals(System.getProperty("operon.db")) ? "/META-INF/operon-dataAccessContext-postgres.xml"
				: "/META-INF/operon-dataAccessContext-local.xml";
		String[] configList = {"/META-INF/applicationContext.xml", dataAccess};
		ApplicationContext appCtx = new ClassPathXmlApplicationContext(configList);
		Operon.getInstance().initialiseApplication("tailorit", appCtx);		
		this.workflowEngine = Operon.getInstance().getWorkflowEngine("tailorit");
		 		 		
	}

	protected void tearDown() throws Exception {
	}

	
	public WorkflowEngine getWorkflowEngine() {
		if (this.workflowEngine == null) {
			try {
				this.initialise();
				
			} catch (Exception e) {
				throw new BaseSystemException(e);
				
			}
		}
		
		return this.workflowEngine;
	}
}
