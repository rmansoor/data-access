/* Copyright (c) 2026 CrossWalk Data. All rights reserved. */



package org.pentaho.platform.dataaccess.datasource.wizard.service;

import java.util.List;

import org.pentaho.platform.dataaccess.datasource.wizard.models.DatasourceDTO;
import org.pentaho.platform.dataaccess.datasource.wizard.models.FileInfo;
import org.pentaho.platform.dataaccess.datasource.wizard.models.ModelInfo;
import org.pentaho.platform.dataaccess.datasource.wizard.sources.csv.FileTransformStats;


public interface ICsvDatasourceService {

  public ModelInfo stageFile( String name, String delimiter, String enclosure, boolean isFirstRowHeader,
                              String encoding ) throws Exception;

  public FileInfo[] getStagedFiles() throws Exception;

  public FileTransformStats generateDomain( DatasourceDTO datasourceDto ) throws Exception;

  public List<String> getPreviewRows( String filename, boolean isFirstRowHeader, int rows, String encoding )
    throws Exception;

  public String getEncoding( String fileName ) throws Exception;
}
